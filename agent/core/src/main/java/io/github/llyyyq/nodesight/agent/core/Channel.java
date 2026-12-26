package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

record Channel(HttpClient client, Binding binding, CpuSampler sampler, MemorySampler memory,
               NetworkSampler network, DiskSampler disk, TcpSampler tcp) {
    Channel(HttpClient client, Binding binding, CpuSampler sampler, MemorySampler memory) {
        this(client, binding, sampler, memory, null, null, null);
    }

    void run() throws InterruptedException, IOException {
        var enabled = binding.capabilities();
        Protocol.require(sampler != null);
        Protocol.require(!enabled.contains("memory") || memory != null);
        Protocol.require(!enabled.contains("disk") || disk != null);
        Protocol.require(!enabled.contains("tcp") || tcp != null);
        Protocol.require(!enabled.contains("network") || network != null);
        var worker = samplingWorker();
        var diskWorker = enabled.contains("disk") ? samplingWorker() : null;
        var tcpWorker = enabled.contains("tcp") ? samplingWorker() : null;
        try {
            connect(new SamplingLane(sampler, memory, network, disk, tcp, worker, diskWorker, tcpWorker));
        } finally {
            // 系统调用可能忽略中断，不能用 ExecutorService.close 等待它返回。
            worker.shutdownNow();
            if (diskWorker != null) {
                diskWorker.shutdownNow();
            }
            if (tcpWorker != null) {
                tcpWorker.shutdownNow();
            }
        }
    }

    static ThreadPoolExecutor samplingWorker() {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(1),
                Thread.ofPlatform().daemon().name("nodesight-sampling").factory());
    }

    private void connect(SamplingLane lane) throws InterruptedException, IOException {
        int backoff = 1000;
        while (true) {
            var inbox = new Inbox();
            WebSocket socket = null;
            try {
                var uri = URI.create(binding.center().replace("https:", "wss:") + "/api/v1/devices/session");
                socket = client.newWebSocketBuilder().header("X-Device-Id", binding.deviceId())
                        .header("Authorization", "Bearer " + binding.credential())
                        .buildAsync(uri, inbox).orTimeout(10, TimeUnit.SECONDS).get();
                String welcome = inbox.read(TimeUnit.SECONDS.toNanos(10));
                if (welcome == null) {
                    throw new IOException();
                }
                try (var session = new ReportSession(binding, welcome, lane, System.nanoTime())) {
                    lane.onIdle(inbox::wake);
                    long connected = System.nanoTime();
                    while (true) {
                        inbox.drain(session);
                        String message = session.next(System::nanoTime);
                        if (message != null) {
                            socket.sendText(message, true).get(3, TimeUnit.SECONDS);
                        }
                        String event = inbox.read(session.delay(System.nanoTime()));
                        if (event != null) {
                            session.receive(event, System::nanoTime);
                        }
                        if (System.nanoTime() - connected >= TimeUnit.SECONDS.toNanos(30)) {
                            backoff = 1000;
                        }
                    }
                }
            } catch (Protocol.Incompatible incompatible) {
                System.err.println("中心协议或指标能力不兼容，请先升级中心并核对绑定能力。");
                throw incompatible;
            } catch (ExecutionException error) {
                if (error.getCause() instanceof WebSocketHandshakeException handshake
                        && handshake.getResponse().statusCode() == 401) {
                    inbox.denied = true;
                }
            } catch (IOException | java.util.concurrent.TimeoutException | IllegalArgumentException transientError) {
                // 会话内未确认的点随本轮丢弃。
            } finally {
                lane.onIdle(null);
                if (socket != null) {
                    socket.abort();
                }
            }
            if (inbox.denied()) {
                System.err.println("认证或策略拒绝，请核查设备授权。");
                throw new IOException();
            }
            System.err.println("连接中断，稍后重连。");
            Thread.sleep(ThreadLocalRandom.current().nextInt(backoff / 2, backoff + 1));
            backoff = Math.min(30000, backoff * 2);
        }
    }

    static final class Inbox implements WebSocket.Listener {
        private static final int CAPACITY = 16;
        private final ArrayDeque<String> events = new ArrayDeque<>(CAPACITY);
        private final StringBuilder fragments = new StringBuilder();
        private boolean closed;
        private boolean signalled;
        private volatile boolean denied;

        // 唤醒信号可合并，不占控制帧队列。先发布再唤醒也不会丢失通知。
        synchronized void wake() {
            signalled = true;
            notifyAll();
        }

        synchronized String read(long nanos) throws IOException, InterruptedException {
            long start = System.nanoTime();
            long left = nanos;
            while (!closed && !signalled && events.isEmpty() && left > 0) {
                TimeUnit.NANOSECONDS.timedWait(this, left);
                left = nanos - (System.nanoTime() - start);
            }
            signalled = false;
            if (closed) {
                throw new IOException();
            }
            return events.poll();
        }

        private synchronized int ready() throws IOException {
            if (closed) {
                throw new IOException();
            }
            return events.size();
        }

        void drain(ReportSession session) throws IOException, InterruptedException {
            // 只处理当前批次，持续入站不能饿死心跳。
            int batch = ready();
            for (int i = 0; i < batch; i++) {
                session.receive(read(0), System::nanoTime);
            }
        }

        boolean denied() {
            return denied;
        }

        private synchronized boolean offer(String text) {
            if (closed || events.size() >= CAPACITY) {
                stop();
                return false;
            }
            events.add(text);
            notifyAll();
            return true;
        }

        private synchronized void stop() {
            closed = true;
            notifyAll();
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            if (fragments.length() + data.length() > 4096) {
                stop();
                return null;
            }
            fragments.append(data);
            if (last) {
                if (!offer(fragments.toString())) {
                    return null;
                }
                fragments.setLength(0);
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
            denied = status == 1008;
            stop();
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            stop();
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
            stop();
            return null;
        }
    }
}
