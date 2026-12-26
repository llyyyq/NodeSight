package io.github.llyyyq.nodesight.center.transport;

import io.github.llyyyq.nodesight.center.ConsoleProbe;
import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.Connection;
import io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.Network;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.Executors;

import static io.github.llyyyq.nodesight.center.device.HeartbeatStatus.ONLINE;
import static io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.metric;
import static java.util.concurrent.TimeUnit.*;
import static org.junit.jupiter.api.Assertions.*;

class DeviceIsolationTest {
    private static final long LIMIT = SECONDS.toNanos(5);

    @Test
    @Timeout(110)
    @EnabledIfSystemProperty(named = "nodesight.d06", matches = "true")
    void d06DuplicateFloodKeepsBothDevicesOnlineAndEveryNormalPointVisible(@TempDir Path dir) throws Exception {
        var tls = TestCertificate.create(dir);
        try (var registry = DeviceRegistry.open(dir.resolve("center.db"));
             var client = tls.client();
             var server = DeviceServer.start(registry, tls.keyStore(), tls.password(), 0)) {
            var network = new Network(client, server.port());
            try (var a = network.connect(network.bind(registry.issue("same").code()));
                 var b = network.connect(network.bind(registry.issue("same").code(), List.of("cpu", "memory", "disk", "network", "tcp")))) {
                assertNotEquals(a.deviceId(), b.deviceId());
                assertNotEquals(a.sessionId(), b.sessionId());
                assertEquals("[\"cpu\"]", a.metricCapabilities().toString());
                assertEquals("[\"cpu\",\"memory\",\"disk\",\"network\",\"tcp\"]", b.metricCapabilities().toString());
                assertEquals(1, a.heartbeat("ACTIVE"));
                assertEquals(1, b.heartbeat("ACTIVE"));
                SECONDS.sleep(5);
                var seed = metric(a).put("sampledAt", Instant.now().toString()).toString();
                send(a, seed, 1, "ACCEPTED");
                var original = registry.history(a.deviceId(), 15);
                assertEquals(1, original.size());
                assertTrue(registry.history(b.deviceId(), 15).isEmpty());

                var repeats = new long[120];
                var normal = new long[12];
                var latency = new long[12];
                var workers = Executors.newFixedThreadPool(2);
                long start = System.nanoTime() + MILLISECONDS.toNanos(250);
                Counts acksA;
                Counts acksB;
                try {
                    var flood = workers.submit(() -> run(registry, a, start, seed, repeats, null));
                    var steady = workers.submit(() -> run(registry, b, start, null, normal, latency));
                    acksA = flood.get(68, SECONDS);
                    acksB = steady.get(6, SECONDS);
                } finally {
                    workers.shutdownNow();
                    assertTrue(workers.awaitTermination(6, SECONDS));
                }
                long elapsed = System.nanoTime() - start;
                assertTrue(elapsed >= SECONDS.toNanos(60));
                checkOnline(registry);
                assertEquals(original, registry.history(a.deviceId(), 15));
                assertEquals(original.getFirst().receivedAt(), registry.cpu(a.deviceId()).receivedAt());
                assertEquals("STALE", registry.cpu(a.deviceId()).status());
                var history = registry.history(b.deviceId(), 15);
                int lost = normal.length - history.size();
                assertEquals(0, lost);
                for (int i = 0; i < normal.length; i++) {
                    assertTrue(repeats[0] < normal[i] && normal[i] < repeats[119]);
                    assertEquals(i + 1, history.get(i).sequence());
                    assertEquals(b.sessionId().toString(), history.get(i).sessionId());
                    assertEquals(i + 1.0, history.get(i).cpuPercent());
                    assertEquals(100L, history.get(i).memory().totalBytes());
                    assertEquals(99L - i, history.get(i).memory().availableBytes());
                    var host = history.get(i).host();
                    assertEquals(53687091200L, host.disk().totalBytes());
                    assertEquals((long) i, host.disk().availableBytes());
                    assertEquals((long) i, host.tcp().established());
                    assertEquals((double) i, host.network().rx().bytesPerSec());
                    assertEquals(12.25 + i, host.network().tx().bytesPerSec());
                }
                assertEquals(0, registry.cpu(a.deviceId()).dropped());
                assertEquals(0, registry.cpu(b.deviceId()).dropped());
                var health = registry.metricHealth();
                // 首个点和窗口开头的重复点可能已过期，不能把一分钟窗口当累计计数。
                assertTrue(health.count() > 0 && health.count() <= 133);
                assertFalse(health.truncated());
                assertEquals(0, health.pending());
                assertEquals(0, health.dropped());
                assertEquals(0, health.errors());
                assertNotNull(health.committedAt());
                assertEquals(2, registry.sessionCounts().onlineDevices());
                System.out.printf(Locale.ROOT,
                        "D06 window=%.3fs A=1+%d duplicateACK B=%d acceptedACK heartbeats=%d+%d lost=%d "
                                + "AperiodMs=%s BperiodMs=%s visibilityUs=%s worstUs=%d%n",
                        elapsed / 1e9, acksA.metrics(), acksB.metrics(), 1 + acksA.beats(), 1 + acksB.beats(),
                        lost, range(repeats), range(normal),
                        Arrays.toString(Arrays.stream(latency).map(n -> (n + 999) / 1000).toArray()),
                        (Arrays.stream(latency).max().orElseThrow() + 999) / 1000);
            }
        }
    }

    private record Counts(int metrics, int beats) {}

    // 两个工作线程共享起点，按绝对时隙投递。迟到超过半个短周期判失败，不能靠挤在窗口尾补发达标。
    private static Counts run(DeviceRegistry registry, Connection c, long start, String seed,
                            long[] times, long[] latency) throws Exception {
        int sent = 0;
        int beats = 0;
        for (int tick = 0; tick < 120; tick++) {
            long target = start + MILLISECONDS.toNanos(500L * tick);
            waitUntil(target);
            if (tick % 20 == 10) {
                assertEquals(1, c.heartbeat("ACTIVE"));
                beats++;
            }
            if (seed != null) {
                times[sent++] = send(c, seed, 1, "DUPLICATE");
                checkOnline(registry);
            } else if (tick % 10 == 8) {
                int seq = sent + 1;
                var point = metric(c, "metric-v2-full.json").put("sampledAt", Instant.now().toString())
                        .put("sequence", seq);
                point.withObject("/metrics").put("cpuPercent", seq)
                        .put("memoryTotalBytes", 100).put("memoryAvailableBytes", 100 - seq)
                        .put("diskAvailableBytes", seq - 1).put("tcpEstablished", seq - 1)
                        .put("networkRxBytesPerSec", seq - 1).put("networkTxBytesPerSec", 12.25 + (seq - 1));
                times[sent] = send(c, point.toString(), seq, "ACCEPTED");
                // 从客户端发送前到 ACK 后两条终端命令均返回，覆盖中心接收至可查的全部耗时。
                var output = ConsoleProbe.query(registry, c.deviceId());
                latency[sent] = System.nanoTime() - times[sent];
                checkVisible(output, c.deviceId(), c.sessionId().toString(), seq, latency[sent]);
                // 窗口中段至少已完成前 28 秒的 56 条重复点及 B 的 6 条新点。
                if (seq == 6) {
                    var stats = registry.metricHealth();
                    assertTrue(stats.count() >= 62);
                    assertTrue(stats.p95Nanos() > 0 && stats.p95Nanos() <= stats.maxNanos());
                }
                sent++;
            } else {
                continue;
            }
            assertTrue(times[sent - 1] - target < MILLISECONDS.toNanos(250), "missed slot " + tick);
        }
        waitUntil(start + SECONDS.toNanos(60));
        assertEquals(times.length, sent);
        assertEquals(6, beats);
        return new Counts(sent, beats);
    }

    private static void waitUntil(long deadline) throws InterruptedException {
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
            NANOSECONDS.sleep(remaining);
        }
    }

    private static long send(Connection c, String frame, int seq, String expected) throws Exception {
        long before = System.nanoTime();
        c.peer().send(frame);
        var ack = c.peer().read();
        assertEquals("metricAck", ack.path("type").asText());
        assertEquals(c.sessionId().toString(), ack.path("sessionId").asText());
        assertTrue(ack.path("sequence").isIntegralNumber());
        assertEquals(seq, ack.path("sequence").asLong());
        assertEquals(expected, ack.path("status").asText());
        return before;
    }

    private static void checkOnline(DeviceRegistry registry) {
        var devices = registry.devices();
        assertEquals(2, devices.size());
        for (var device : devices) {
            assertEquals("same", device.alias());
            assertEquals(ONLINE, device.heartbeatStatus());
        }
    }

    private static void checkVisible(String output, String id, String session, int seq, long elapsed) {
        assertTrue(elapsed >= 0 && elapsed <= LIMIT, "late point " + seq);
        int index = seq - 1;
        var values = List.of("cpuPercent=" + (double) seq, "memoryTotalBytes=100",
                "memoryAvailableBytes=" + (100 - seq), "memoryUsedPercent=" + (seq / 100.0 * 100),
                "memoryMissing=-", "diskTotalBytes=53687091200", "diskAvailableBytes=" + index, "diskMissing=-",
                "networkRxBytesPerSec=" + (double) index, "networkTxBytesPerSec=" + (12.25 + index),
                "networkRxMissing=-", "networkTxMissing=-", "tcpEstablished=" + index, "tcpMissing=-");
        var live = List.of("heartbeatStatus=ONLINE", "metricStatus=FRESH", "memoryStatus=FRESH", "diskStatus=FRESH",
                "networkRxStatus=FRESH", "networkTxStatus=FRESH", "tcpStatus=FRESH");
        var continuous = List.of("missing=-", "gap=false", "memoryGap=false", "diskGap=false",
                "networkRxGap=false", "networkTxGap=false", "tcpGap=false");
        assertTrue(matches(output, "deviceId=" + id + " ", values, live), "missing live value " + seq);
        assertTrue(matches(output, "sessionId=" + session + " sequence=" + seq + " ", values, continuous),
                "missing history point " + seq);
    }

    private static boolean matches(String output, String prefix, List<String> values, List<String> states) {
        return output.lines().filter(line -> line.startsWith(prefix))
                .map(line -> Arrays.asList(line.split(" ")))
                .anyMatch(fields -> fields.containsAll(values) && fields.containsAll(states));
    }

    private static String range(long[] times) {
        long min = Long.MAX_VALUE;
        long max = 0;
        for (int i = 1; i < times.length; i++) {
            long interval = times[i] - times[i - 1];
            min = Math.min(min, interval);
            max = Math.max(max, interval);
        }
        return String.format(Locale.ROOT, "%.3f..%.3f", min / 1e6, max / 1e6);
    }

    @Test
    void d06VisibilityRequiresBothQueriesForTheRightDeviceWithinFiveSeconds() {
        var memory = " memoryTotalBytes=100 memoryAvailableBytes=99 memoryUsedPercent=1.0 memoryMissing=- ";
        var host = "diskTotalBytes=53687091200 diskAvailableBytes=0 diskMissing=- networkRxBytesPerSec=0.0 "
                + "networkRxMissing=- networkTxBytesPerSec=12.25 networkTxMissing=- tcpEstablished=0 tcpMissing=-";
        var live = "deviceId=b heartbeatStatus=ONLINE cpuPercent=1.0 metricStatus=FRESH droppedSamples=0"
                + memory + "memoryStatus=FRESH lastMemoryAt=now " + host
                + " diskStatus=FRESH networkRxStatus=FRESH networkTxStatus=FRESH tcpStatus=FRESH\n";
        var point = "sessionId=s sequence=1 cpuPercent=1.0 missing=-" + memory + "memoryGap=false gap=false "
                + host + " diskGap=false networkRxGap=false networkTxGap=false tcpGap=false";
        checkVisible(live + point, "b", "s", 1, LIMIT);
        // 7 / 100.0 * 100 的实际输出与 CPU 的 7.0 不同。
        var seventh = (live + point).replace("sequence=1", "sequence=7").replace("cpuPercent=1.0", "cpuPercent=7.0")
                .replace("memoryAvailableBytes=99", "memoryAvailableBytes=93")
                .replace("memoryUsedPercent=1.0", "memoryUsedPercent=7.000000000000001")
                .replace("diskAvailableBytes=0", "diskAvailableBytes=6").replace("tcpEstablished=0", "tcpEstablished=6")
                .replace("RxBytesPerSec=0.0", "RxBytesPerSec=6.0").replace("TxBytesPerSec=12.25", "TxBytesPerSec=18.25");
        checkVisible(seventh, "b", "s", 7, LIMIT);
        for (var key : List.of("gap", "memoryGap", "diskGap", "networkRxGap", "networkTxGap", "tcpGap")) {
            var broken = point.replace(key + "=false", key + "=true");
            assertThrows(AssertionError.class, () -> checkVisible(live + broken, "b", "s", 1, 0));
        }
        for (var field : List.of("diskAvailableBytes=0", "networkRxBytesPerSec=0.0", "networkTxBytesPerSec=12.25",
                "tcpEstablished=0")) {
            var split = live.replace(field, "") + live.replace("cpuPercent=1.0", "");
            assertThrows(AssertionError.class, () -> checkVisible(split + point, "b", "s", 1, 0));
            var rows = point.replace(field, "") + "\n" + point.replace("cpuPercent=1.0", "");
            assertThrows(AssertionError.class, () -> checkVisible(live + rows, "b", "s", 1, 0));
            assertThrows(AssertionError.class, () -> checkVisible(live.replace(field, field + "9") + point, "b", "s", 1, 0));
            assertThrows(AssertionError.class, () -> checkVisible(live + point.replace(field, ""), "b", "s", 1, 0));
        }
        assertThrows(AssertionError.class, () -> checkVisible(live.replace(memory, " ") + point, "b", "s", 1, 0));
        assertThrows(AssertionError.class, () -> checkVisible(live + point.replace(memory, " "), "b", "s", 1, 0));
        assertThrows(AssertionError.class, () -> checkVisible(live + point, "b", "s", 1, LIMIT + 1));
        assertThrows(AssertionError.class, () -> checkVisible(live, "b", "s", 1, 0));
        assertThrows(AssertionError.class, () -> checkVisible(point, "b", "s", 1, 0));
        assertThrows(AssertionError.class, () -> checkVisible(live + point.replace("sequence=1", "sequence=2"),
                "b", "s", 1, 0));
        for (var field : List.of("metricStatus", "memoryStatus", "diskStatus", "networkRxStatus", "networkTxStatus", "tcpStatus")) {
            String stale = live.replace(field + "=FRESH", field + "=STALE");
            assertThrows(AssertionError.class, () -> checkVisible(stale + point, "b", "s", 1, 0));
        }
        assertThrows(AssertionError.class, () -> checkVisible(live + point, "a", "s", 1, 0));
        assertThrows(AssertionError.class, () -> checkVisible(live + point, "b", "old", 1, 0));
    }
}
