package io.github.llyyyq.nodesight.center.transport;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.llyyyq.nodesight.center.ConsoleProbe;
import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.Connection;
import io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.Network;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.List;

import static io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.metric;
import static org.junit.jupiter.api.Assertions.*;

class MemoryIntegrationTest {
    private static TestCertificate tls;
    private DeviceRegistry registry;
    private HttpClient client;
    private DeviceServer server;
    private Network network;

    @BeforeAll
    static void certificate(@TempDir Path dir) throws Exception {
        tls = TestCertificate.create(dir);
    }

    @BeforeEach
    void start(@TempDir Path dir) {
        registry = DeviceRegistry.open(dir.resolve("test.db"));
        client = tls.client();
        server = DeviceServer.start(registry, tls.keyStore(), tls.password(), 0);
        network = new Network(client, server.port());
    }

    @AfterEach
    void stop() {
        try (var db = registry; var http = client; var listener = server) {
            // 逆序关闭入口、客户端与库。
        }
    }

    private Connection open(String... caps) throws Exception {
        var c = network.connect(network.bind(registry.issue("metrics").code(), List.of(caps)));
        assertEquals(1, c.heartbeat("ACTIVE"));
        return c;
    }

    private ObjectNode joint(Connection c) throws Exception {
        return metric(c, "metric-v2-memory.json");
    }

    private void submit(Connection c, ObjectNode point, String status) throws Exception {
        c.peer().send(point.toString());
        var reply = c.peer().read();
        assertEquals("metricAck", reply.path("type").asText());
        assertEquals(status, reply.path("status").asText());
        assertEquals(point.path("sequence"), reply.path("sequence"));
    }

    @Test
    void d01WelcomeOnlyAdvertisesBoundImplementedCapabilities() throws Exception {
        try (var c = open("cpu", "memory", "disk")) {
            assertEquals("[\"cpu\",\"memory\"]", c.metricCapabilities().toString());
        }
    }

    @Test
    void d01CpuOnlyCannotUploadMemory() throws Exception {
        try (var c = open("cpu")) {
            c.peer().send(joint(c).toString());
            c.peer().expectClosed(1008);
            assertTrue(registry.history(c.deviceId(), 15).isEmpty());
        }
    }

    @Test
    void d01MissingKeysAreAlsoProtectedAndEmptyScopeStillAllowsHeartbeat() throws Exception {
        try (var c = open("cpu")) {
            var point = metric(c);
            point.putObject("missingReasons").put("memory", "UNAVAILABLE");
            c.peer().send(point.toString());
            c.peer().expectClosed(1008);
            assertTrue(registry.history(c.deviceId(), 15).isEmpty());
            assertTrue(ConsoleProbe.query(registry, c.deviceId()).contains("memoryStatus=NOT_ENABLED"));
        }
        try (var c = open("disk")) {
            assertEquals("[]", c.metricCapabilities().toString());
            var point = metric(c);
            point.withObject("/metrics").remove("cpuPercent");
            point.putObject("missingReasons").put("cpuPercent", "UNAVAILABLE");
            c.peer().send(point.toString());
            c.peer().expectClosed(1008);
            assertTrue(registry.history(c.deviceId(), 15).isEmpty());
        }
    }

    @Test
    void d01MalformedMemoryRejectsWholeFrame() throws Exception {
        var device = network.bind(registry.issue("bounds").code(), List.of("cpu", "memory"));
        for (int i = 0; i < 16; i++) {
            try (var c = network.connect(device)) {
                assertEquals(1, c.heartbeat("ACTIVE"));
                var point = joint(c);
                var values = point.withObject("/metrics");
                var reasons = point.putObject("missingReasons");
                switch (i) {
                    case 0 -> values.put("memoryTotalBytes", 0).put("memoryAvailableBytes", 0);
                    case 1 -> values.put("memoryAvailableBytes", -1);
                    case 2 -> values.put("memoryAvailableBytes", 8589934593L);
                    case 3 -> values.put("memoryTotalBytes", java.math.BigInteger.ONE.shiftLeft(63));
                    case 4 -> values.put("memoryAvailableBytes", 1.0);
                    case 5 -> values.putNull("memoryAvailableBytes");
                    case 6 -> values.put("memoryTotalBytes", "8589934592");
                    case 7 -> values.remove("memoryTotalBytes");
                    case 8 -> values.remove("memoryAvailableBytes");
                    case 9 -> values.put("memoryUsedPercent", 75);
                    case 10 -> reasons.put("memory", "UNAVAILABLE");
                    case 11 -> reasons.put("memoryAvailableBytes", "UNAVAILABLE");
                    case 12 -> reasons.put("memoryTotalBytes", "PERMISSION_DENIED");
                    case 13 -> reasons.put("memoryUsedPercent", "UNAVAILABLE");
                    case 14 -> {
                        values.remove("memoryAvailableBytes");
                        reasons.put("memoryAvailableBytes", "NO_INTERVAL");
                    }
                    case 15 -> {
                        values.remove("memoryAvailableBytes");
                        reasons.put("memoryAvailableBytes", "UNAVAILABLE").put("memory", "UNAVAILABLE");
                    }
                }
                c.peer().send(point.toString());
                c.peer().expectClosed(1008);
            }
        }
        assertTrue(registry.history(device.deviceId(), 15).isEmpty());
    }

    @Test
    void d02CpuOnlyFrameWithinJointGrantDoesNotRefreshMemoryOrInventReason() throws Exception {
        try (var c = open("cpu", "memory")) {
            submit(c, joint(c), "ACCEPTED");
            var first = registry.cpu(c.deviceId()).lastMemoryAt();
            assertNotNull(first);
            submit(c, metric(c).put("sequence", 2), "ACCEPTED");
            assertEquals(first, registry.cpu(c.deviceId()).lastMemoryAt());
            String absent = "memoryTotalBytes=- memoryAvailableBytes=- memoryUsedPercent=- memoryMissing=- ";
            assertTrue(ConsoleProbe.query(registry, c.deviceId()).lines().anyMatch(line ->
                    line.startsWith("deviceId=") && line.contains(absent + "memoryStatus=FRESH lastMemoryAt=" + first)));
            submit(c, joint(c).put("sequence", 3), "ACCEPTED");
            var rows = ConsoleProbe.query(registry, c.deviceId()).lines().filter(l -> l.startsWith("sessionId=")).toList();
            assertEquals(3, rows.size());
            assertTrue(rows.get(0).endsWith("memoryGap=false"));
            assertTrue(rows.get(1).endsWith(" gap=false " + absent + "memoryGap=true"));
            assertTrue(rows.get(2).contains(" gap=false "));
            assertTrue(rows.get(2).endsWith("memoryUsedPercent=75.0 memoryMissing=- memoryGap=true"));
        }
    }

    @Test
    void d02PartialAndAbsentReadingsNeverBorrowValuesAndOnlyBreakTheirOwnSeries() throws Exception {
        try (var c = open("cpu", "memory")) {
            var point = joint(c);
            var values = point.withObject("/metrics");
            var reasons = point.putObject("missingReasons");
            values.put("memoryTotalBytes", Long.MAX_VALUE).put("memoryAvailableBytes", Long.MAX_VALUE);
            submit(c, point, "ACCEPTED");
            values.put("futureField", 4);
            submit(c, point, "DUPLICATE");
            values.remove("memoryAvailableBytes");
            reasons.put("memoryAvailableBytes", "UNAVAILABLE");
            submit(c, point.put("sequence", 2), "ACCEPTED");
            var list = ConsoleProbe.query(registry, c.deviceId()).lines().skip(1).findFirst().orElseThrow();
            assertTrue(list.contains("memoryTotalBytes=9223372036854775807 memoryAvailableBytes=- "
                    + "memoryUsedPercent=- memoryMissing=UNAVAILABLE memoryStatus=FRESH"));
            reasons.put("memoryAvailableBytes", "PERMISSION_DENIED");
            submit(c, point, "CONFLICT");
            values.remove("memoryTotalBytes");
            reasons.removeAll().put("memory", "PERMISSION_DENIED");
            submit(c, point.put("sequence", 3), "ACCEPTED");
            values.put("memoryTotalBytes", 1).put("memoryAvailableBytes", 0);
            reasons.removeAll();
            submit(c, point.put("sequence", 4), "ACCEPTED");
            values.remove("cpuPercent");
            reasons.put("cpuPercent", "NO_INTERVAL");
            submit(c, point.put("sequence", 5), "ACCEPTED");
            values.put("cpuPercent", 0);
            reasons.removeAll();
            submit(c, point.put("sequence", 6), "ACCEPTED");
            var rows = ConsoleProbe.query(registry, c.deviceId()).lines().filter(l -> l.startsWith("sessionId=")).toList();
            assertEquals(6, rows.size());
            assertTrue(rows.getFirst().contains("memoryUsedPercent=0.0 "));
            assertTrue(rows.get(2).contains("memoryTotalBytes=- memoryAvailableBytes=- memoryUsedPercent=- "
                    + "memoryMissing=PERMISSION_DENIED"));
            assertTrue(rows.getLast().contains("memoryUsedPercent=100.0 "));
            for (int index = 0; index < rows.size(); index++) {
                assertTrue(rows.get(index).contains(" gap=" + (index >= 4) + " "));
                assertTrue(rows.get(index).endsWith("memoryGap=" + (index >= 1 && index <= 3)));
            }
        }
    }

    @Test
    void d03OneFrameOneFactEvenWhenOnlyMemoryChanges() throws Exception {
        try (var c = open("cpu", "memory")) {
            var point = joint(c);
            submit(c, point, "ACCEPTED");
            submit(c, point, "DUPLICATE");
            point.withObject("/metrics").put("memoryAvailableBytes", 0);
            submit(c, point, "CONFLICT");
            assertEquals(1, registry.history(c.deviceId(), 15).size());
            var text = ConsoleProbe.query(registry, c.deviceId());
            assertEquals(2, text.lines().filter(line -> line.contains("memoryUsedPercent=75.0 ")).count());
        }
    }
}
