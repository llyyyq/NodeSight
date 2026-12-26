package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class HostLaneThreadsTest {
    private static final String ACTIVE = "{\"type\":\"heartbeatAck\",\"state\":\"ACTIVE\",\"epoch\":1}";
    private final AtomicLong now = new AtomicLong();
    private final CountDownLatch entered = new CountDownLatch(3);
    private final CountDownLatch proceed = new CountDownLatch(1);
    private final CountDownLatch releaseDisk = new CountDownLatch(1);
    private final Semaphore idle = new Semaphore(0);
    private volatile boolean lateReadReturned;
    private final AtomicInteger diskReads = new AtomicInteger();
    private final AtomicInteger coreReads = new AtomicInteger();

    private void await(CountDownLatch gate) throws IOException {
        try {
            if (!gate.await(10, SECONDS)) {
                throw new IOException("sampling gate timed out");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }

    private DiskSampler disk() {
        return DiskSampler.reopen(new DiskSampler.Source() {
            public String identity() { return "synthetic"; }

            public DiskSampler.Value capacity(String id) throws IOException {
                int read = diskReads.incrementAndGet();
                if (read == 1) {
                    entered.countDown();
                    await(releaseDisk);
                    lateReadReturned = true;
                }
                return new DiskSampler.Value(100, read);
            }
        });
    }

    private ReportSession open(SamplingLane lane) throws IOException {
        var all = List.of("cpu", "memory", "disk", "network", "tcp");
        var device = UUID.randomUUID().toString();
        var welcome = JSON.createObjectNode().put("type", "connected").put("deviceId", device)
                .put("sessionId", UUID.randomUUID().toString());
        welcome.set("metricCapabilities", JSON.valueToTree(all));
        var binding = new Binding("https://127.0.0.1:443", "test", device, "dummy", all);
        return new ReportSession(binding, welcome.toString(), lane, now.get());
    }

    @Test
    void blockedDiskDoesNotQueueOrDelayOtherLanesAndHeartbeat() throws Exception {
        var card = new NetworkSampler.Identity() {};
        var network = new NetworkSampler(() -> new NetworkSampler.Reading(card,
                new NetworkSampler.Octets(10L * coreReads.get()), new NetworkSampler.Octets(20L * coreReads.get())),
                now::get);
        var cpu = new CpuSampler(() -> {
            int read = coreReads.incrementAndGet();
            if (read == 2) {
                entered.countDown();
                await(proceed);
            }
            return new CpuSampler.Counters(1, read, read);
        });
        var tcp = new TcpSampler((ipv6, expired) -> {
            if (!ipv6 && now.get() == SECONDS.toNanos(5)) {
                entered.countDown();
                await(proceed);
            }
            return new TcpSampler.Value(ipv6 ? 1 : NANOSECONDS.toSeconds(now.get()));
        }, now::get);

        var coreWorker = Channel.samplingWorker();
        var diskWorker = Channel.samplingWorker();
        var tcpWorker = Channel.samplingWorker();
        var workers = List.of(coreWorker, diskWorker, tcpWorker);
        var threads = ConcurrentHashMap.<Thread>newKeySet();
        try {
            var memory = new MemorySampler(() -> new MemorySampler.Value(100, coreReads.get()));
            var lane = new SamplingLane(cpu, memory, network, disk(), tcp, coreWorker, diskWorker, tcpWorker);
            lane.onIdle(() -> {
                threads.add(Thread.currentThread());
                idle.release();
            });
            try (var session = open(lane)) {
                assertEquals("heartbeat", field(parse(session.next(now::get)), "type"));
                assertEquals(0, coreReads.get());
                session.receive(ACTIVE, now::get);
                assertTrue(idle.tryAcquire(1, 5, SECONDS));
                assertEquals(1, coreReads.get());
                assertNull(session.next(now::get));

                now.set(SECONDS.toNanos(5));
                assertNull(session.next(now::get));
                assertTrue(entered.await(5, SECONDS));
                assertEquals(0, idle.availablePermits());
                proceed.countDown();
                assertTrue(idle.tryAcquire(2, 5, SECONDS));
                now.set(6_499_999_999L);
                assertNull(session.next(now::get));
                now.incrementAndGet();
                checkFrame(session.next(now::get), 1);

                now.set(SECONDS.toNanos(10));
                assertEquals("heartbeat", field(parse(session.next(now::get)), "type"));
                session.receive(ACTIVE, now::get);
                collect(session, 2, 2);
                assertEquals(1, diskReads.get());
                assertTrue(diskWorker.getQueue().isEmpty());

                releaseDisk.countDown();
                assertTrue(idle.tryAcquire(1, 5, SECONDS));
                assertTrue(lateReadReturned);
                assertEquals(3, threads.size());
                assertNull(session.next(now::get));
                now.set(SECONDS.toNanos(15));
                collect(session, 3, 3);
                assertEquals(2, diskReads.get());
            }
        } finally {
            proceed.countDown();
            releaseDisk.countDown();
            workers.forEach(worker -> worker.shutdownNow());
            assertAll(workers.stream().map(worker -> () -> assertTrue(worker.awaitTermination(5, SECONDS))));
        }
    }

    // 工作线程可能在 next 返回前完成。先收齐工作位释放信号，再按需取帧。
    private void collect(ReportSession session, int sequence, int tasks) throws Exception {
        var frame = session.next(now::get);
        assertTrue(idle.tryAcquire(tasks, 5, SECONDS));
        checkFrame(frame == null ? session.next(now::get) : frame, sequence);
    }

    private void checkFrame(String text, int sequence) throws IOException {
        var frame = parse(text);
        assertEquals("metric.sample", field(frame, "type"));
        assertEquals(sequence, frame.required("sequence").asInt());
        var values = frame.required("metrics");
        assertEquals(50d, values.required("cpuPercent").asDouble());
        assertEquals(100, values.required("memoryTotalBytes").asInt());
        assertEquals(sequence + 1, values.required("memoryAvailableBytes").asInt());
        assertEquals(2d, values.required("networkRxBytesPerSec").asDouble());
        assertEquals(4d, values.required("networkTxBytesPerSec").asDouble());
        assertEquals(5 * sequence + 1, values.required("tcpEstablished").asInt());
        if (sequence < 3) {
            assertEquals(6, values.size());
            assertEquals(1, frame.required("missingReasons").size());
            assertEquals("UNAVAILABLE", frame.at("/missingReasons/disk").asText());
        } else {
            assertTrue(frame.path("missingReasons").isEmpty());
            assertEquals(100, values.required("diskTotalBytes").asInt());
            assertEquals(2, values.required("diskAvailableBytes").asInt());
        }
    }
}
