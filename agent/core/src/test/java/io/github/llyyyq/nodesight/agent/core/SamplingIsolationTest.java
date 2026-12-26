package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;
import static org.junit.jupiter.api.Assertions.*;

class SamplingIsolationTest {
    private static final long SECOND = 1_000_000_000L;
    private static final String ACTIVE = "{\"type\":\"heartbeatAck\",\"state\":\"ACTIVE\",\"epoch\":1}";
    private final String device = UUID.randomUUID().toString();
    private final Binding binding = new Binding("https://127.0.0.1:443", "test", device, "dummy");

    private String welcome() {
        return JSON.createObjectNode().put("type", "connected").put("deviceId", device)
                .put("sessionId", UUID.randomUUID().toString()).toString();
    }

    @Test
    void d02BlockedBaselineCannotDelayHeartbeatOrReconnect() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cpu = new CpuSampler(() -> {
            entered.countDown();
            try {
                assertTrue(release.await(2, TimeUnit.SECONDS), "Connection blocked on CPU baseline");
            } catch (InterruptedException failure) {
                throw new AssertionError(failure);
            }
            return new CpuSampler.Counters(1, 1, 1);
        });
        var memory = new MemorySampler(() -> fail());
        var worker = Channel.samplingWorker();
        var lane = new SamplingLane(cpu, memory, worker);
        try {
            var c = new ReportSession(binding, welcome(), lane, 0);
            c.next(() -> 0);
            c.receive(ACTIVE, () -> 0);
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            assertEquals("heartbeat", parse(c.next(() -> 10 * SECOND)).path("type").asText());
            assertEquals("UNAVAILABLE", parse(c.next(() -> 10 * SECOND)).at("/missingReasons/cpuPercent").asText());
            c.close();
            var replacement = new ReportSession(binding, welcome(), lane, 10 * SECOND);
            assertEquals("heartbeat", parse(replacement.next(() -> 10 * SECOND)).path("type").asText());
            replacement.receive(ACTIVE, () -> 10 * SECOND);
            var unavailable = parse(replacement.next(() -> 15 * SECOND));
            assertEquals(1, unavailable.path("sequence").asLong());
            assertEquals(1, unavailable.path("missingReasons").size());
            assertEquals(1, worker.getTaskCount());
            assertTrue(worker.getQueue().isEmpty());
            replacement.close();
        } finally {
            release.countDown();
            worker.shutdown();
            assertTrue(worker.awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    private final ArrayDeque<Runnable> work = new ArrayDeque<>();
    private final AtomicLong clock = new AtomicLong();
    private Runnable reconnect;
    private ReportSession replacement;
    private String session = UUID.randomUUID().toString();
    private int reads;

    private ReportSession open(SamplingLane lane) throws Exception {
        var local = new Binding(binding.center(), "test", device, "dummy", List.of("cpu", "memory"));
        var connected = JSON.createObjectNode().put("type", "connected").put("deviceId", device)
                .put("sessionId", session);
        connected.putArray("metricCapabilities").add("cpu").add("memory");
        var c = new ReportSession(local, connected.toString(), lane, clock.get());
        c.next(clock::get);
        c.receive(ACTIVE, clock::get);
        return c;
    }

    private String at(ReportSession c, long now) throws Exception {
        clock.set(now);
        return c.next(clock::get);
    }

    private String state(String value, long epoch) {
        return JSON.createObjectNode().put("type", "deviceState").put("sessionId", session)
                .put("state", value).put("epoch", epoch).toString();
    }

    @Test
    void d02BudgetAndFreshBaselineAfterLateMemory() throws Exception {
        for (long elapsed : new long[]{1_499_999_999L, 1_500_000_000L, 1_500_000_001L}) {
            clock.set(0);
            reads = 0;
            var cpu = new CpuSampler(() -> new CpuSampler.Counters(1, ++reads, reads < 3 ? 0 : 100));
            var lane = new SamplingLane(cpu, new MemorySampler(() -> {
                if (reads == 2) {
                    clock.addAndGet(elapsed);
                }
                return new MemorySampler.Value(100, 25);
            }), work::add);
            var c = open(lane);
            work.remove().run();
            assertNull(at(c, 5 * SECOND));
            work.remove().run();
            var point = parse(c.next(clock::get));
            if (elapsed < 1_500_000_000L) {
                assertEquals(0, point.at("/metrics/cpuPercent").asDouble(-1));
                assertEquals(25, point.at("/metrics/memoryAvailableBytes").asLong());
                continue;
            }
            assertEquals("UNAVAILABLE", point.at("/missingReasons/cpuPercent").asText());
            assertEquals("UNAVAILABLE", point.at("/missingReasons/memory").asText());
            assertNull(c.next(clock::get));
            clock.set(7 * SECOND);
            work.remove().run();
            assertEquals("heartbeat", parse(at(c, 10 * SECOND)).path("type").asText());
            c.receive(ACTIVE, clock::get);
            assertNull(at(c, 12 * SECOND - 1));
            assertTrue(work.isEmpty());
            assertNull(at(c, 12 * SECOND));
            work.remove().run();
            var recovered = parse(c.next(clock::get));
            assertEquals(2, recovered.path("sequence").asLong());
            assertEquals(0, recovered.at("/metrics/cpuPercent").asDouble(-1));
            assertEquals(4, reads);
        }
    }

    @Test
    void d04QueuedPauseDiscardsCompletedPointBeforeSequenceAllocation() throws Exception {
        var lane = new SamplingLane(new CpuSampler(() -> new CpuSampler.Counters(1, ++reads, 0)),
                new MemorySampler(() -> new MemorySampler.Value(10, 0)), work::add);
        var c = open(lane);
        work.remove().run();
        assertNull(at(c, 5 * SECOND));
        work.remove().run();
        c.receive(state("PAUSED", 2), clock::get);
        assertNull(c.next(clock::get));
        c.receive(state("ACTIVE", 3), clock::get);
        clock.set(6 * SECOND);
        work.remove().run();
        assertEquals("heartbeat", parse(at(c, 10 * SECOND)).path("type").asText());
        c.receive(ACTIVE, clock::get);
        assertNull(at(c, 11 * SECOND - 1));
        assertTrue(work.isEmpty());
        assertNull(at(c, 11 * SECOND));
        work.remove().run();
        var point = parse(c.next(clock::get));
        assertEquals(3, point.path("epoch").asLong());
        assertEquals(1, point.path("sequence").asLong());
    }

    @Test
    void d03LateReadCannotSeedReplacementOrSpendItsSequence() throws Exception {
        var memoryReads = new AtomicLong();
        var lane = new SamplingLane(new CpuSampler(() -> {
            if (++reads == 2) {
                // 在旧连接的系统调用内部模拟换代，直到新连接完成首心跳才返回。
                reconnect.run();
            }
            return new CpuSampler.Counters(1, reads, reads < 3 ? 0 : 100);
        }), new MemorySampler(() -> {
            memoryReads.incrementAndGet();
            return new MemorySampler.Value(10, 0);
        }), work::add);
        var old = open(lane);
        work.remove().run();
        assertNull(at(old, 5 * SECOND));
        reconnect = () -> {
            old.close();
            session = UUID.randomUUID().toString();
            try {
                replacement = open(lane);
            } catch (Exception error) {
                throw new AssertionError(error);
            }
            assertTrue(work.isEmpty());
        };
        work.remove().run();
        assertEquals(0, memoryReads.get());
        assertNull(at(replacement, 6 * SECOND));
        work.remove().run();
        assertNull(at(replacement, 11 * SECOND - 1));
        assertTrue(work.isEmpty());
        assertNull(at(replacement, 11 * SECOND));
        work.remove().run();
        var point = parse(replacement.next(clock::get));
        assertEquals(session, point.path("sessionId").asText());
        assertEquals(1, point.path("sequence").asLong());
        assertEquals(0, point.at("/metrics/cpuPercent").asDouble(-1));
        assertEquals(1, memoryReads.get());
    }

    @Test
    void d02PublishedOnTimeSurvivesLatePickupWithoutRebasing() throws Exception {
        for (long pickup : new long[]{6_500_000_000L, 6_501_000_000L}) {
            clock.set(0);
            reads = 0;
            var lane = new SamplingLane(new CpuSampler(() -> new CpuSampler.Counters(1, ++reads, reads)),
                    new MemorySampler(() -> new MemorySampler.Value(100, 25)), work::add);
            var c = open(lane);
            work.remove().run();
            assertNull(at(c, 5 * SECOND));
            clock.set(6_499_000_000L);
            work.remove().run();
            var first = parse(at(c, pickup));
            assertEquals(50, first.at("/metrics/cpuPercent").asDouble(-1));
            assertEquals(25, first.at("/metrics/memoryAvailableBytes").asLong());
            assertEquals("heartbeat", parse(at(c, 10 * SECOND)).path("type").asText());
            c.receive(ACTIVE, clock::get);
            assertNull(c.next(clock::get));
            work.remove().run();
            var second = parse(c.next(clock::get));
            assertEquals(2, second.path("sequence").asLong());
            assertEquals(50, second.at("/metrics/cpuPercent").asDouble(-1));
            assertEquals(3, reads);
        }
    }

    @Test
    void d02DeadlineWithNoPublicationRejectsSubsequentCompletion() throws Exception {
        var lane = new SamplingLane(new CpuSampler(() -> new CpuSampler.Counters(1, ++reads, 0)),
                new MemorySampler(() -> {
                    try {
                        var point = parse(at(replacement, 6_500_000_000L));
                        assertEquals("UNAVAILABLE", point.at("/missingReasons/memory").asText());
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                    return new MemorySampler.Value(100, 25);
                }), work::add);
        replacement = open(lane);
        work.remove().run();
        assertNull(at(replacement, 5 * SECOND));
        work.remove().run();
        assertNull(at(replacement, 6_501_000_000L));
        assertEquals(1, work.size());
    }


    @Test
    void d02SlowBaselinesRetryOncePerPeriodAndRecover() throws Exception {
        var lane = new SamplingLane(new CpuSampler(() -> {
            if (++reads <= 2) {
                clock.addAndGet(1_500_000_000L);
            }
            return new CpuSampler.Counters(1, reads, 0);
        }), new MemorySampler(() -> new MemorySampler.Value(100, 25)), work::add);
        var c = open(lane);
        for (long start : new long[]{0, 5 * SECOND}) {
            assertEquals(1_500_000_000L, c.delay(start));
            work.remove().run();
            assertNull(c.next(clock::get));
            assertEquals(3_500_000_000L, c.delay(clock.get()));
            assertNull(at(c, start + 5 * SECOND - 1));
            assertTrue(work.isEmpty());
            if (start == 5 * SECOND) {
                assertEquals("heartbeat", parse(at(c, 10 * SECOND)).path("type").asText());
                c.receive(ACTIVE, clock::get);
            }
            var missing = parse(at(c, start + 5 * SECOND));
            assertEquals("UNAVAILABLE", missing.at("/missingReasons/cpuPercent").asText());
            assertEquals(1, work.size());
        }
        work.remove().run();
        assertNull(at(c, 15 * SECOND - 1));
        assertTrue(work.isEmpty());
        assertNull(at(c, 15 * SECOND));
        work.remove().run();
        assertEquals(0, parse(c.next(clock::get)).at("/metrics/cpuPercent").asDouble(-1));
        assertEquals(4, reads);
    }

    @Test
    void d02RuntimeFailuresAreLocalAndErrorsStillEscape() throws Exception {
        var lane = new SamplingLane(new CpuSampler(() -> {
            if (++reads == 2) {
                throw new IllegalStateException("private");
            }
            if (reads == 4) {
                throw new AssertionError("fatal");
            }
            return new CpuSampler.Counters(1, reads, 0);
        }), new MemorySampler(() -> {
            if (reads == 3) {
                throw new IllegalArgumentException("private");
            }
            return new MemorySampler.Value(100, 25);
        }), work::add);
        var c = open(lane);
        work.remove().run();
        assertNull(at(c, 5 * SECOND));
        work.remove().run();
        String missing = c.next(clock::get);
        assertFalse(missing.contains("private"));
        assertEquals("UNAVAILABLE", parse(missing).at("/missingReasons/cpuPercent").asText());
        assertEquals(25, parse(missing).at("/metrics/memoryAvailableBytes").asLong());
        assertEquals("heartbeat", parse(at(c, 10 * SECOND)).path("type").asText());
        c.receive(ACTIVE, clock::get);
        assertNull(c.next(clock::get));
        work.remove().run();
        var next = parse(c.next(clock::get));
        assertEquals("UNAVAILABLE", next.at("/missingReasons/memory").asText());
        assertNull(at(c, 15 * SECOND));
        assertThrows(AssertionError.class, work.remove()::run);
        c.receive(state("ACTIVE", 3), clock::get);
        work.remove().run();
        assertEquals(5, reads);
    }

    @Test
    void d03ShutdownInterruptsBlockedReadWithoutWaitingForItsMonitor() throws Exception {
        var entered = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var worker = Channel.samplingWorker();
        var lane = new SamplingLane(new CpuSampler(() -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await(3, TimeUnit.SECONDS);
            } catch (InterruptedException expected) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
            return new CpuSampler.Counters(1, 1, 0);
        }), new MemorySampler(() -> fail()), worker);
        try (var c = open(lane)) {
            assertTrue(entered.await(1, TimeUnit.SECONDS));
        } finally {
            worker.shutdownNow();
        }
        assertTrue(interrupted.await(1, TimeUnit.SECONDS));
        assertTrue(worker.awaitTermination(1, TimeUnit.SECONDS));
    }


    @Test
    void d04CompletionWakesCurrentInboxButCannotHideDisconnect() throws Exception {
        var inbox = new Channel.Inbox();
        var lane = new SamplingLane(new CpuSampler(() -> new CpuSampler.Counters(1, ++reads, 0)),
                new MemorySampler(() -> fail()), work::add);
        var c = open(lane);
        lane.onIdle(inbox::wake);
        work.remove().run();
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(1),
                () -> assertNull(inbox.read(5 * SECOND)));
        inbox.wake();
        inbox.onClose(null, 1011, "");
        assertThrows(java.io.IOException.class, () -> inbox.drain(c));
    }


    @Test
    void d02RejectedSubmissionReleasesOnlyItsOwnSlot() {
        var rejected = new java.util.concurrent.RejectedExecutionException();
        var attempts = new AtomicLong();
        var lane = new SamplingLane(new CpuSampler(() -> new CpuSampler.Counters(1, ++reads, 0)),
                new MemorySampler(() -> fail()), task -> {
                    if (attempts.incrementAndGet() == 1) {
                        throw rejected;
                    }
                    work.add(task);
                });
        assertSame(rejected, assertThrows(java.util.concurrent.RejectedExecutionException.class,
                () -> lane.start(0, clock::get, true, false)));
        assertFalse(lane.busy());
        var accepted = lane.start(0, clock::get, true, false);
        assertNotNull(accepted);
        assertNull(lane.start(0, clock::get, true, false));
        assertEquals(1, work.size());
        work.remove().run();
        assertEquals(CpuSampler.Missing.BASELINE, accepted.result.cpu());
        assertFalse(lane.busy());
        assertEquals(1, reads);
    }

}
