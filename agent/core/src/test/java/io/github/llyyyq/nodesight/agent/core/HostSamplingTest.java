package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;
import static org.junit.jupiter.api.Assertions.*;

class HostSamplingTest {
    private static final String ACTIVE = "{\"type\":\"heartbeatAck\",\"state\":\"ACTIVE\",\"epoch\":1}";
    private final String device = UUID.randomUUID().toString();
    private String session;
    private final List<String> all = List.of("cpu", "memory", "disk", "network", "tcp");
    private final ArrayDeque<Runnable> core = new ArrayDeque<>(), disk = new ArrayDeque<>(), tcp = new ArrayDeque<>();
    private long now;
    private int reads;
    private int memoryReads;
    private int networkReads;
    private long diskDuration;
    private int diskReads;
    private boolean diskFailure;
    private boolean cpuFailure;
    private final NetworkSampler.Identity card = new NetworkSampler.Identity() {};
    private final SamplingLane lane = new SamplingLane(
            new CpuSampler(() -> {
                if (cpuFailure) {
                    throw new java.io.IOException();
                }
                return new CpuSampler.Counters(1, ++reads, reads);
            }),
            new MemorySampler(() -> {
                memoryReads++;
                return new MemorySampler.Value(10, 0);
            }),
            NetworkSampler.reopen(card, () -> {
                networkReads++;
                return new NetworkSampler.Reading(card, new NetworkSampler.Octets(10), new NetworkSampler.Octets(20));
            }),
            DiskSampler.reopen(new DiskSampler.Source() {
                public String identity() { return "local"; }
                public DiskSampler.Value capacity(String id) {
                    diskReads++;
                    now += diskDuration;
                    if (diskFailure) {
                        throw new IllegalStateException("private");
                    }
                    return new DiskSampler.Value(42, 0);
                }
            }), new TcpSampler((ipv6, expired) -> new TcpSampler.Value(1)), core::add, disk::add, tcp::add);

    private ReportSession open(List<String> local, List<String> offered) throws Exception {
        session = UUID.randomUUID().toString();
        var welcome = JSON.createObjectNode().put("type", "connected").put("deviceId", device).put("sessionId", session);
        welcome.set("metricCapabilities", JSON.valueToTree(offered));
        var binding = new Binding("https://127.0.0.1:443", "test", device, "dummy", local);
        var c = new ReportSession(binding, welcome.toString(), lane, now);
        assertEquals("heartbeat", parse(c.next(() -> now)).path("type").asText());
        assertTrue(core.isEmpty() && disk.isEmpty() && tcp.isEmpty());
        c.receive(ACTIVE, () -> now);
        return c;
    }

    private String at(ReportSession c, long ms) throws Exception {
        now = ms * 1_000_000;
        return c.next(() -> now);
    }

    @Test
    void repeatedCoreRebuildKeepsAuxiliaryCadence() throws Exception {
        var c = open(all, all);
        core.remove().run();
        for (int cycle = 0; cycle < 2; cycle++) {
            long base = cycle * 10000L;
            assertNull(at(c, base + 5000));
            disk.remove().run();
            tcp.remove().run();
            var expired = parse(at(c, base + 6500));
            assertEquals(2 * cycle + 1, expired.path("sequence").asInt());
            assertEquals(42, expired.at("/metrics/diskTotalBytes").asLong());
            assertEquals(2, expired.at("/metrics/tcpEstablished").asInt());
            now = (base + 9800) * 1_000_000;
            core.remove().run();
            assertNull(at(c, base + 9800));
            now = (base + 9900) * 1_000_000;
            core.remove().run();
            assertNull(at(c, base + 9900));
            assertEquals("heartbeat", field(parse(at(c, base + 10000)), "type"));
            assertTrue(disk.isEmpty() && tcp.isEmpty());
            c.receive(ACTIVE, () -> now);
            assertNull(at(c, base + 10000));
            assertEquals(1, disk.size(), "disk at heartbeat boundary");
            assertEquals(1, tcp.size());
            assertTrue(core.isEmpty());
            disk.remove().run();
            tcp.remove().run();
            var frame = parse(at(c, base + 10000));
            assertEquals(2 * cycle + 2, frame.path("sequence").asInt());
            assertEquals(42, frame.at("/metrics/diskTotalBytes").asLong());
            assertEquals(2, frame.at("/metrics/tcpEstablished").asInt());
            assertEquals("UNAVAILABLE", frame.at("/missingReasons/cpuPercent").asText());
            assertNull(at(c, base + 14900));
            assertTrue(core.isEmpty() && disk.isEmpty() && tcp.isEmpty());
        }
        assertNull(at(c, 25000));
        core.remove().run();
        disk.remove().run();
        tcp.remove().run();
        var recovered = parse(at(c, 25000));
        assertEquals(5, recovered.path("sequence").asInt());
        assertEquals(8, recovered.required("metrics").size());
    }

    @Test
    void cpuRecoveryKeepsAllOtherMetrics() throws Exception {
        checkCpuRecovery(all);
    }

    @Test
    void cpuRecoveryKeepsMemoryWithoutIndependentLanes() throws Exception {
        checkCpuRecovery(List.of("cpu", "memory"));
    }

    @Test
    void cpuRecoveryKeepsNetworkWithoutIndependentLanes() throws Exception {
        checkCpuRecovery(List.of("cpu", "network"));
    }

    private void checkCpuRecovery(List<String> enabled) throws Exception {
        var c = open(enabled, all);
        core.remove().run();
        for (int sequence = 1; sequence <= 4; sequence++) {
            long tick = sequence * 5000L;
            if (tick % 10000 == 0) {
                assertEquals("heartbeat", field(parse(at(c, tick)), "type"));
                c.receive(ACTIVE, () -> now);
            }
            cpuFailure = sequence == 1;
            assertNull(at(c, tick));
            if (enabled.contains("disk")) {
                disk.remove().run();
                tcp.remove().run();
            }
            long finish = tick == 10000 ? 10900 : tick;
            now = finish * 1_000_000;
            if (!core.isEmpty()) {
                core.remove().run();
            }
            String message = at(c, finish);
            assertNotNull(message, "missing frame at " + tick);
            var point = parse(message);
            assertEquals(sequence, point.path("sequence").asLong());
            var metrics = point.required("metrics");
            assertEquals(enabled.contains("memory") ? sequence : 0, memoryReads);
            assertEquals(enabled.contains("network") ? sequence + 1 : 0, networkReads);
            if (enabled.contains("memory")) {
                assertEquals(10, metrics.path("memoryTotalBytes").asInt(-1));
                assertEquals(0, metrics.path("memoryAvailableBytes").asInt(-1));
            }
            if (enabled.contains("network")) {
                assertEquals(0, metrics.path("networkRxBytesPerSec").asDouble(-1));
                assertEquals(0, metrics.path("networkTxBytesPerSec").asDouble(-1));
            }
            if (enabled.contains("disk")) {
                assertEquals(42, metrics.path("diskTotalBytes").asInt());
                assertEquals(2, metrics.path("tcpEstablished").asInt());
            }
            if (sequence < 4) {
                assertEquals(sequence == 1 ? "UNAVAILABLE" : "NO_INTERVAL",
                        point.at("/missingReasons/cpuPercent").asText());
                assertFalse(metrics.has("cpuPercent"));
            } else {
                assertEquals(50, metrics.path("cpuPercent").asDouble(-1));
            }
            if (sequence == 3) {
                assertEquals(2, reads);
                assertNull(at(c, 15900));
                assertTrue(core.isEmpty() && disk.isEmpty() && tcp.isEmpty());
            }
        }
    }

    @Test
    void cpuOnlyStillWaitsForFullRecoveryInterval() throws Exception {
        var c = open(List.of("cpu"), all);
        core.remove().run();
        cpuFailure = true;
        assertNull(at(c, 5000));
        core.remove().run();
        assertEquals("UNAVAILABLE", parse(at(c, 5000)).at("/missingReasons/cpuPercent").asText());
        cpuFailure = false;
        assertEquals("heartbeat", field(parse(at(c, 10000)), "type"));
        c.receive(ACTIVE, () -> now);
        assertNull(at(c, 10000));
        now = 10_900_000_000L;
        core.remove().run();
        assertEquals("NO_INTERVAL", parse(at(c, 10900)).at("/missingReasons/cpuPercent").asText());
        assertNull(at(c, 15899));
        assertTrue(core.isEmpty());
        assertNull(at(c, 15900));
        core.remove().run();
        assertEquals(50, parse(at(c, 15900)).at("/metrics/cpuPercent").asDouble(-1));
    }

    @Test
    void cpuBaselineAfterFailureDoesNotMoveDiskTick() throws Exception {
        var c = open(List.of("cpu", "disk"), all);
        core.remove().run();
        cpuFailure = true;
        assertNull(at(c, 5000));
        core.remove().run();
        disk.remove().run();
        assertEquals("UNAVAILABLE", parse(at(c, 5000)).at("/missingReasons/cpuPercent").asText());
        cpuFailure = false;
        assertEquals("heartbeat", field(parse(at(c, 10000)), "type"));
        c.receive(ACTIVE, () -> now);
        assertNull(at(c, 10000));
        disk.remove().run();
        now = 10_900_000_000L;
        core.remove().run();
        assertEquals("NO_INTERVAL", parse(at(c, 10900)).at("/missingReasons/cpuPercent").asText());
        assertNull(at(c, 15000));
        assertEquals(1, disk.size());
        assertTrue(core.isEmpty());
        disk.remove().run();
        var frame = parse(at(c, 15000));
        assertEquals(42, frame.at("/metrics/diskTotalBytes").asLong());
        assertEquals("NO_INTERVAL", frame.at("/missingReasons/cpuPercent").asText());
    }

    @Test
    void deadlineIsPerLaneAndLatePickupPreservesBaseline() throws Exception {
        var c = open(all, all);
        core.remove().run();
        assertNull(at(c, 4999));
        var before = Instant.now();
        assertNull(at(c, 5000));
        var after = Instant.now();
        assertEquals(1, disk.size());
        assertEquals(1, tcp.size());
        now = 6_499_000_000L;
        core.remove().run();
        tcp.remove().run();
        assertNull(at(c, 6499));
        diskDuration = 1_000_000;
        disk.remove().run();
        assertEquals(1, diskReads);
        assertEquals(6_500_000_000L, now);
        diskDuration = 0;
        var first = parse(at(c, 6501));
        Instant sampled = Instant.parse(field(first, "sampledAt"));
        assertFalse(sampled.isBefore(before) || sampled.isAfter(after));
        assertEquals(6, first.required("metrics").size());
        assertEquals("UNAVAILABLE", first.at("/missingReasons/disk").asText());
        assertEquals(2, first.at("/metrics/tcpEstablished").asInt());
        assertEquals("heartbeat", field(parse(at(c, 10000)), "type"));
        c.receive(ACTIVE, () -> now);
        assertNull(at(c, 10000));
        core.remove().run();
        disk.remove().run();
        tcp.remove().run();
        assertEquals(8, parse(at(c, 10000)).required("metrics").size());
        assertEquals(3, reads);
    }

    @Test
    void blockedCoreAndTcpDoNotQueueOrStarveDisk() throws Exception {
        var c = open(all, all);
        assertNull(at(c, 5000));
        disk.remove().run();
        var first = parse(at(c, 6500));
        assertEquals(2, first.required("metrics").size());
        assertEquals(5, first.required("missingReasons").size());
        assertEquals("heartbeat", field(parse(at(c, 10000)), "type"));
        c.receive(ACTIVE, () -> now);
        assertNull(at(c, 10000));
        disk.remove().run();
        assertEquals(2, parse(at(c, 10000)).required("metrics").size());
        assertEquals(1, core.size());
        assertEquals(1, tcp.size());
        core.remove().run();
        tcp.remove().run();
        assertEquals(0, reads);
    }

    @Test
    void discardAllOnPauseAndReconnect() throws Exception {
        var c = open(all, all);
        core.remove().run();
        assertNull(at(c, 5000));
        core.remove().run();
        disk.remove().run();
        String push = "{\"type\":\"deviceState\",\"sessionId\":\"" + session + "\",\"state\":\"PAUSED\",\"epoch\":2}";
        c.receive(push, () -> now);
        tcp.remove().run();
        assertNull(at(c, 5000));
        c.receive(push.replace("PAUSED", "ACTIVE").replace(":2}", ":3}"), () -> now);
        core.remove().run();
        assertEquals("heartbeat", field(parse(at(c, 10000)), "type"));
        c.receive(ACTIVE, () -> now);
        assertNull(at(c, 10000));
        core.remove().run();
        disk.remove().run();
        tcp.remove().run();
        var point = parse(at(c, 10000));
        assertEquals(1, point.path("sequence").asInt());
        assertEquals(3, point.path("epoch").asInt());
        c.close();
        assertThrows(Incompatible.class, () -> open(all, List.of("cpu")));
        var subset = open(List.of("cpu"), all);
        core.remove().run();
        assertNull(at(subset, 15000));
        core.remove().run();
        assertEquals(1, parse(at(subset, 15000)).required("metrics").size());
        assertTrue(disk.isEmpty() && tcp.isEmpty());
    }

    @Test
    void oldAuxiliarySlotsCannotPublishIntoReplacement() throws Exception {
        var old = open(all, all);
        core.remove().run();
        assertNull(at(old, 5000));
        core.remove().run();
        old.close();
        var lateDisk = disk.remove();
        var lateTcp = tcp.remove();
        var replacement = open(all, all);
        core.remove().run();
        assertNull(at(replacement, 10000));
        assertTrue(disk.isEmpty() && tcp.isEmpty());
        lateDisk.run();
        assertEquals(0, diskReads);
        lateTcp.run();
        core.remove().run();
        var frame = parse(at(replacement, 10000));
        assertEquals(session, field(frame, "sessionId"));
        assertEquals(1, frame.path("sequence").asLong());
        assertEquals(5, frame.required("metrics").size());
        assertEquals(2, frame.required("missingReasons").size());
    }

    @Test
    void auxiliaryDeadlineUsesCompletionNotPickup() throws Exception {
        var c = open(all, all);
        core.remove().run();
        assertNull(at(c, 5000));
        core.remove().run();
        now = 6_499_000_000L;
        disk.remove().run();
        var frame = parse(at(c, 6500));
        assertEquals(42, frame.at("/metrics/diskTotalBytes").asLong());
        assertEquals("UNAVAILABLE", frame.at("/missingReasons/tcpEstablished").asText());
        tcp.remove().run();
        assertNull(at(c, 6501));
        assertTrue(core.isEmpty());
    }

    @Test
    void diskFailureDoesNotExposeDetailsOrInvalidateOtherSources() throws Exception {
        var c = open(all, all);
        core.remove().run();
        diskFailure = true;
        assertNull(at(c, 5000));
        disk.remove().run();
        tcp.remove().run();
        core.remove().run();
        String text = at(c, 5001);
        assertFalse(text.contains("private"));
        var frame = parse(text);
        assertEquals(6, frame.required("metrics").size());
        assertEquals("UNAVAILABLE", frame.at("/missingReasons/disk").asText());
    }

    @Test
    void synchronousRejectionAfterReentryPreservesNewSlot() {
        var rejected = new RejectedExecutionException();
        class ReentrantExecutor implements java.util.concurrent.Executor {
            final SamplingLane worker = new SamplingLane(
                    new CpuSampler(() -> new CpuSampler.Counters(1, ++reads, reads)), null, this);
            boolean nested;

            @Override
            public void execute(Runnable task) {
                if (nested) {
                    core.add(task);
                    return;
                }
                task.run();
                assertFalse(worker.busy());
                nested = true;
                assertNotNull(worker.start(now, () -> now, false, false));
                assertTrue(worker.busy());
                throw rejected;
            }
        }
        var worker = new ReentrantExecutor().worker;
        assertSame(rejected, assertThrows(RejectedExecutionException.class,
                () -> worker.start(now, () -> now, true, false)));
        assertTrue(worker.busy());
        assertNull(worker.start(now, () -> now, true, false));
        assertEquals(1, core.size());
        assertEquals(1, reads);
        core.remove().run();
        assertEquals(2, reads);
        assertFalse(worker.busy());
    }

    @Test
    void rejectedOldRunnableCannotReadOrReleaseNewSlot() {
        var worker = new SamplingLane(new CpuSampler(() -> new CpuSampler.Counters(1, ++reads, reads)),
                null, task -> {
                    core.add(task);
                    if (core.size() == 1) {
                        throw new RejectedExecutionException();
                    }
                });
        assertThrows(RejectedExecutionException.class, () -> worker.start(0, () -> now, true, false));
        assertNotNull(worker.start(0, () -> now, true, false));
        core.remove().run();
        assertTrue(worker.busy());
        assertEquals(0, reads);
        core.remove().run();
        assertFalse(worker.busy());
    }
}
