package io.github.llyyyq.nodesight.center.transport;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

final class DeviceWork implements AutoCloseable {
    private static final long MAX_WAIT_NANOS = Duration.ofSeconds(2).toNanos();

    // 首次心跳可能等待 SQLite 写锁，后续心跳只访问内存。
    final ThreadPoolExecutor bindings = worker("bind", 8);
    final ThreadPoolExecutor firstBeats = worker("first-heartbeat", 16);
    final ThreadPoolExecutor regularBeats = worker("heartbeat", 32);

    private static ThreadPoolExecutor worker(String name, int capacity) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(capacity),
                Thread.ofPlatform().name("device-" + name).inheritInheritableThreadLocals(false).factory());
    }

    boolean expired(long submitted) {
        return bindings.isShutdown() || System.nanoTime() - submitted >= MAX_WAIT_NANOS;
    }

    @Override
    public void close() {
        // 停止接收，待执行任务只返回繁忙，已开始的事务按存储层超时完成。
        bindings.shutdown();
        firstBeats.shutdown();
        regularBeats.shutdown();
        bindings.close();
        firstBeats.close();
        regularBeats.close();
    }
}
