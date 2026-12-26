package io.github.llyyyq.nodesight.center.transport;

import io.github.llyyyq.nodesight.center.ConsoleProbe;
import io.github.llyyyq.nodesight.center.device.DeviceAccess.Registration;
import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import io.github.llyyyq.nodesight.center.telemetry.CpuSample;
import io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.Connection;
import io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.Network;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.metric;
import static org.junit.jupiter.api.Assertions.*;

class HostRestartTest {
    private static final List<String> CAPABILITIES = List.of("cpu", "memory", "disk", "network", "tcp");
    private static final List<String> STATUS = List.of("metric", "memory", "disk", "networkRx", "networkTx", "tcp");
    private static final List<String> GAPS = List.of("gap", "memoryGap", "diskGap", "networkRxGap", "networkTxGap", "tcpGap");

    @Test
    void d02D03D05RestartKeepsHistoryAndBreaksAllSeriesOnce(@TempDir Path dir) throws Exception {
        var tls = TestCertificate.create(dir);
        var db = dir.resolve("devices.db");
        Registration device;
        CpuSample original;
        try (var registry = DeviceRegistry.open(db); var client = tls.client();
             var server = DeviceServer.start(registry, tls.keyStore(), tls.password(), 0)) {
            registry.markReady();
            var network = new Network(client, server.port());
            device = network.bind(registry.issue("restart").code(), CAPABILITIES);
            try (var first = network.connect(device)) {
                startSession(first);
                submit(first, 1, false);
                var rows = registry.history(device.deviceId(), 15);
                assertEquals(1, rows.size());
                original = rows.getFirst();
                assertEquals(first.sessionId().toString(), original.sessionId());
                assertEquals(1, original.sequence());
            }
        }

        try (var registry = DeviceRegistry.open(db); var client = tls.client();
             var server = DeviceServer.start(registry, tls.keyStore(), tls.password(), 0)) {
            registry.markReady();
            var id = device.deviceId();
            assertEquals(List.of(original), registry.history(id, 15));
            var before = ConsoleProbe.query(registry, id);
            checkStatus(row(before, "deviceId=" + id), "MISSING");
            var old = row(before, "sessionId=" + original.sessionId() + " sequence=1");
            assertTrue(old.containsAll(List.of("cpuPercent=42.5", "memoryUsedPercent=75.0", "diskAvailableBytes=0",
                    "networkRxBytesPerSec=0.0", "networkTxBytesPerSec=12.25", "tcpEstablished=0")));

            var network = new Network(client, server.port());
            try (var next = network.connect(device)) {
                assertEquals(id, next.deviceId());
                assertNotEquals(original.sessionId(), next.sessionId().toString());
                startSession(next);
                var online = row(ConsoleProbe.query(registry, id), "deviceId=" + id);
                assertTrue(online.contains("heartbeatStatus=ONLINE"));
                checkStatus(online, "MISSING");

                for (int seq = 1; seq <= 2; seq++) {
                    submit(next, seq, true);
                    var rows = registry.history(id, 15);
                    assertEquals(seq + 1, rows.size());
                    assertEquals(original, rows.getFirst());
                    // 排除超过 10 秒的时间缺口，首个断点应仅由会话切换产生。
                    assertFalse(rows.getLast().receivedAt().isAfter(rows.get(seq - 1).receivedAt().plusSeconds(10)));
                    var output = ConsoleProbe.query(registry, id);
                    var live = row(output, "deviceId=" + id);
                    assertTrue(live.contains("heartbeatStatus=ONLINE"));
                    checkStatus(live, "FRESH");
                    var history = row(output, "sessionId=" + next.sessionId() + " sequence=" + seq);
                    var values = List.of("cpuPercent=" + (10.5 + seq), "memoryTotalBytes=100",
                            "memoryAvailableBytes=" + (100 - seq), "memoryUsedPercent=" + (double) seq,
                            "diskTotalBytes=1000", "diskAvailableBytes=" + (200 + seq),
                            "networkRxBytesPerSec=" + (30.25 + seq), "networkTxBytesPerSec=" + (40.5 + seq),
                            "tcpEstablished=" + (50 + seq));
                    for (var value : values) {
                        assertTrue(live.contains(value), value);
                        assertTrue(history.contains(value), value);
                    }
                    for (var gap : GAPS) {
                        assertTrue(history.contains(gap + "=" + (seq == 1)), gap);
                    }
                }
            }
        }
    }

    private static void startSession(Connection c) throws Exception {
        assertEquals(CAPABILITIES, c.metricCapabilities().valueStream().map(node -> node.asText()).toList());
        assertEquals(1, c.heartbeat("ACTIVE"));
    }

    private static void submit(Connection c, int seq, boolean restarted) throws Exception {
        var frame = metric(c, "metric-v2-full.json").put("sequence", seq).put("sampledAt", Instant.now().toString());
        if (restarted) {
            frame.withObject("/metrics").put("cpuPercent", 10.5 + seq)
                    .put("memoryTotalBytes", 100).put("memoryAvailableBytes", 100 - seq)
                    .put("diskTotalBytes", 1000).put("diskAvailableBytes", 200 + seq)
                    .put("networkRxBytesPerSec", 30.25 + seq).put("networkTxBytesPerSec", 40.5 + seq)
                    .put("tcpEstablished", 50 + seq);
        }
        c.peer().send(frame.toString());
        var ack = c.peer().read();
        assertEquals("metricAck", ack.path("type").asText());
        assertEquals("ACCEPTED", ack.path("status").asText());
        assertEquals(c.sessionId().toString(), ack.path("sessionId").asText());
        assertEquals(seq, ack.path("sequence").asLong());
    }

    private static List<String> row(String output, String prefix) {
        var rows = output.lines().filter(line -> line.startsWith(prefix + " ")).toList();
        assertEquals(1, rows.size());
        return List.of(rows.getFirst().split(" "));
    }

    private static void checkStatus(List<String> fields, String expected) {
        for (var key : STATUS) {
            assertTrue(fields.contains(key + "Status=" + expected), key);
        }
    }
}
