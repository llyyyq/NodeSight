package io.github.llyyyq.nodesight.center.transport;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.llyyyq.nodesight.center.ConsoleProbe;
import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.Connection;
import io.github.llyyyq.nodesight.center.transport.DeviceAccessIntegrationTest.Network;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpClient;
import java.nio.file.Files;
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
        assertEquals(c.sessionId().toString(), reply.path("sessionId").asText());
        assertEquals(4, reply.size());
    }

    @Test
    void d01WelcomeOnlyAdvertisesBoundImplementedCapabilities() throws Exception {
        try (var c = open("cpu", "memory", "future")) {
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
        try (var c = open("future")) {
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

    private static final String RX = "networkRxBytesPerSec";
    private static final String TX = "networkTxBytesPerSec";

    @Test
    void d03FullFrameUsesOneKeyAndIgnoresUnknownExtensions() throws Exception {
        try (var c = open("tcp", "cpu", "memory", "network", "disk", "future")) {
            assertEquals("[\"cpu\",\"memory\",\"disk\",\"network\",\"tcp\"]", c.metricCapabilities().toString());
            var point = metric(c, "metric-v2-full.json");
            var values = point.withObject("/metrics");
            values.put("future", "ignored");
            submit(c, point, "ACCEPTED");
            values.put("future", 1);
            submit(c, point, "DUPLICATE");
            values.put(TX, 0);
            submit(c, point, "CONFLICT");
            values.remove(RX);
            point.put("sequence", 2).putObject("missingReasons").put(RX, "NO_INTERVAL");
            submit(c, point, "ACCEPTED");
            point.withObject("/missingReasons").put(RX, "UNAVAILABLE");
            submit(c, point, "CONFLICT");
            submit(c, metric(c).put("sequence", 3), "ACCEPTED");
            var rows = registry.history(c.deviceId(), 15);
            assertEquals(3, rows.size());
            var host = rows.getFirst().host();
            assertEquals(53687091200L, host.disk().totalBytes());
            assertEquals(0L, host.disk().availableBytes());
            assertEquals(0L, host.tcp().established());
            assertEquals(0d, host.network().rx().bytesPerSec());
            assertEquals(12.25, host.network().tx().bytesPerSec());
            var net = rows.get(1).host().network();
            assertEquals("NO_INTERVAL", net.rx().missing().name());
            assertEquals(0d, net.tx().bytesPerSec());
            assertNull(rows.getLast().host().network());
        }
    }

    private void reject(Connection c, ObjectNode point) throws Exception {
        var before = registry.cpu(c.deviceId());
        c.peer().send(point.toString());
        c.peer().expectClosed(1008);
        assertTrue(registry.history(c.deviceId(), 15).isEmpty());
        assertEquals(before.receivedAt(), registry.cpu(c.deviceId()).receivedAt());
        assertNull(registry.metricHealth().committedAt());
    }

    @Test
    void d04UnauthorizedValuesAndReasonsRejectEvenWithCpu() throws Exception {
        for (String key : List.of("disk", RX, "tcpEstablished")) {
            for (boolean missing : List.of(true, false)) {
                try (var c = open("cpu", "future")) {
                    var point = metric(c);
                    var values = point.withObject("/metrics");
                    if (missing) {
                        point.putObject("missingReasons").put(key, "UNAVAILABLE");
                    } else if (key.equals("disk")) {
                        values.put("diskTotalBytes", 1).put("diskAvailableBytes", 0);
                    } else {
                        values.put(key, 0);
                    }
                    if (key.equals(RX)) values.put(TX, 0);
                    reject(c, point);
                }
            }
        }
    }

    @Test
    void d01DiskAndTcpCanBeReportedIndependently() throws Exception {
        for (var cap : List.of("disk", "tcp")) {
            try (var c = open("cpu", cap)) {
                var point = metric(c);
                point.putObject("missingReasons").put(cap.equals("disk") ? "disk" : "tcpEstablished", "PERMISSION_DENIED");
                submit(c, point, "ACCEPTED");
                var host = registry.history(c.deviceId(), 15).getFirst().host();
                assertEquals(cap.equals("disk"), host.disk() != null);
                assertEquals(cap.equals("tcp"), host.tcp() != null);
            }
        }
    }

    @Test
    void d04ReservedKeysCannotMasqueradeAsExtensions() throws Exception {
        for (var container : List.of("/metrics", "/missingReasons")) {
            var keys = new java.util.ArrayList<>(List.of("diskUsedPercent", "network", "tcp"));
            if (container.equals("/metrics")) {
                keys.add("disk");
            } else {
                keys.addAll(List.of("diskTotalBytes", "diskAvailableBytes"));
            }
            for (var key : keys) {
                try (var c = open("cpu", "disk", "network", "tcp")) {
                    var point = metric(c);
                    point.withObject(container).put(key, "UNAVAILABLE");
                    reject(c, point);
                }
            }
        }
    }

    @Test
    void d04InvalidFullFrameIsRejectedBeforeAnyWrite() throws Exception {
        var device = network.bind(registry.issue("invalid").code(), List.of("cpu", "memory", "disk", "network", "tcp"));
        for (int i = 0; i < 21; i++) {
            try (var c = network.connect(device)) {
                assertEquals(1, c.heartbeat("ACTIVE"));
                var point = metric(c, "metric-v2-full.json");
                var values = point.withObject("/metrics");
                var reasons = point.putObject("missingReasons");
                switch (i) {
                    case 0 -> values.remove(RX);
                    case 1 -> values.remove(TX);
                    case 2 -> values.remove("diskTotalBytes");
                    case 3 -> values.remove("diskAvailableBytes");
                    case 4 -> values.put("diskTotalBytes", 0);
                    case 5 -> values.put("diskAvailableBytes", 53687091201L);
                    case 6 -> values.put("diskAvailableBytes", 1.0);
                    case 7 -> values.put("tcpEstablished", -1);
                    case 8 -> values.put("tcpEstablished", java.math.BigInteger.ONE.shiftLeft(63));
                    case 9 -> values.put("tcpEstablished", "0");
                    case 10 -> values.putNull("diskTotalBytes");
                    case 11 -> values.putNull(TX);
                    case 12 -> values.put(RX, -0.25);
                    case 13 -> values.put(TX, true);
                    case 14 -> reasons.put(RX, "NO_INTERVAL");
                    case 15 -> reasons.put("disk", "UNAVAILABLE");
                    case 16 -> reasons.put("tcpEstablished", "PERMISSION_DENIED");
                    case 17 -> {
                        values.remove("tcpEstablished");
                        reasons.put("tcpEstablished", "NO_INTERVAL");
                    }
                    case 18 -> {
                        values.remove(List.of("diskTotalBytes", "diskAvailableBytes"));
                        reasons.put("disk", "NO_INTERVAL");
                    }
                    case 19 -> {
                        values.remove(RX);
                        reasons.putNull(RX);
                    }
                    case 20 -> values.remove("cpuPercent");
                }
                reject(c, point);
            }
        }
    }

    @Test
    void d02HostConsoleSeparatesDirectionsAndGaps() throws Exception {
        try (var c = open("cpu", "memory", "network", "disk", "tcp")) {
            var full = metric(c, "metric-v2-full.json");
            submit(c, full, "ACCEPTED");
            var text = ConsoleProbe.query(registry, c.deviceId());
            assertTrue(text.contains("diskTotalBytes=53687091200 diskAvailableBytes=0"));
            assertTrue(text.contains("tcpEstablished=0"));
            assertFalse(text.contains("diskUsedPercent"));
            for (int seq : List.of(2, 4)) {
                String missing = seq == 2 ? RX : TX;
                String other = seq == 2 ? TX : RX;
                var point = full.deepCopy().put("sequence", seq);
                point.withObject("/metrics").put(other, 0).remove(missing);
                point.putObject("missingReasons").put(missing, "NO_INTERVAL");
                submit(c, point, "ACCEPTED");
                var live = ConsoleProbe.query(registry, c.deviceId()).lines().skip(1).findFirst().orElseThrow();
                assertTrue(live.contains(missing + "=- " + missing.replace("BytesPerSec", "Missing") + "=NO_INTERVAL"));
                assertTrue(live.contains(other + "=0.0 "));
                submit(c, full.put("sequence", seq + 1), "ACCEPTED");
            }
            submit(c, metric(c).put("sequence", 6), "ACCEPTED");
            var output = ConsoleProbe.query(registry, c.deviceId());
            var live = output.lines().skip(1).findFirst().orElseThrow();
            assertTrue(live.contains("diskTotalBytes=- diskAvailableBytes=- diskMissing=-"));
            assertTrue(live.contains("tcpEstablished=- tcpMissing=-"));
            assertTrue(live.contains("networkRxStatus=FRESH"));
            var rows = output.lines().filter(l -> l.startsWith("sessionId=")).toList();
            assertEquals(6, rows.size());
            for (int i = 0; i < 6; i++) {
                var row = rows.get(i);
                assertTrue(row.contains("networkRxGap=" + (i == 1 || i == 2 || i == 5)));
                assertTrue(row.contains("networkTxGap=" + (i >= 3)));
                assertTrue(row.contains("diskGap=" + (i == 5)));
                assertTrue(row.contains("tcpGap=" + (i == 5)));
            }
        }
    }

    @Test
    void d01OnlyBoundHostMetricsCanBeMissing() throws Exception {
        try (var c = open("cpu", "tcp")) {
            var point = metric(c);
            point.putObject("missingReasons").put("tcpEstablished", "UNAVAILABLE");
            submit(c, point, "ACCEPTED");
            var text = ConsoleProbe.query(registry, c.deviceId());
            assertTrue(text.contains("tcpEstablished=- tcpMissing=UNAVAILABLE"));
            assertTrue(text.contains("tcpStatus=MISSING lastTcpAt=-"));
            assertTrue(text.contains("diskStatus=NOT_ENABLED lastDiskAt=-"));
            assertTrue(text.contains("networkTxStatus=NOT_ENABLED lastNetworkTxAt=-"));
        }
    }

    // 按原文定位，替换前就验证唯一性；零换零也必须命中。
    private static String replaceOnce(String text, String source, String replacement) {
        int start = text.indexOf(source);
        assertTrue(start >= 0, () -> "未找到样例片段 " + source);
        assertEquals(start, text.lastIndexOf(source), () -> "样例片段不唯一 " + source);
        return text.substring(0, start) + replacement + text.substring(start + source.length());
    }

    private static String number(String frame, String key, String token) {
        String original = switch (key) {
            case "cpuPercent" -> "42.5";
            case "networkRxBytesPerSec", "tcpEstablished" -> "0";
            case "networkTxBytesPerSec" -> "12.25";
            case "diskTotalBytes" -> "53687091200";
            default -> throw new AssertionError(key);
        };
        String prefix = "\"" + key + "\": ";
        String end = key.equals("tcpEstablished") ? "\n" : ",";
        return replaceOnce(frame, prefix + original + end, prefix + token + end);
    }

    @Test
    void d01RawEditsRequireExactlyOneSource() {
        var rx = "\"networkRxBytesPerSec\": 0,";
        assertEquals(rx, number(rx, "networkRxBytesPerSec", "0"));
        assertThrows(AssertionError.class, () -> number("\"networkRxBytesPerSec\":0,", "networkRxBytesPerSec", "0"));
        assertThrows(AssertionError.class, () -> number(rx + rx, "networkRxBytesPerSec", "0"));
    }

    private String raw(Connection c) throws Exception {
        var sample = Files.readString(Path.of("../contracts/examples/metric-v2-full.json"));
        var device = replaceOnce(sample, "\"demo-device-01\"", "\"" + c.deviceId() + "\"");
        return replaceOnce(device, "\"demo-session-01\"", "\"" + c.sessionId() + "\"");
    }

    @Test
    void d01RawOutOfRangeNumbersNeverCommit() throws Exception {
        var device = network.bind(registry.issue("bounds").code(), List.of("cpu", "memory", "disk", "network", "tcp"));
        for (String replacement : List.of(
                "networkRxBytesPerSec\": -1e-400", "networkTxBytesPerSec\": -1e-400",
                "networkRxBytesPerSec\": 1e-400", "networkTxBytesPerSec\": 1e-400",
                "cpuPercent\": -1e-400", "cpuPercent\": 1e-400", "cpuPercent\": 100.0000000000000000001",
                "networkRxBytesPerSec\": 1e309", "networkTxBytesPerSec\": 1e2147483647",
                "cpuPercent\": 1e-2147483647", "cpuPercent\": 1e999999999999999999999",
                "tcpEstablished\": 0.0", "diskTotalBytes\": 1e3", "cpuPercent\": 1, \"cpuPercent\": 2")) {
            try (var c = network.connect(device)) {
                c.heartbeat("ACTIVE");
                var parts = replacement.split("\": ", 2);
                var frame = number(raw(c), parts[0], parts[1]);
                c.peer().send(frame);
                c.peer().expectClosed(1008);
                assertTrue(registry.history(c.deviceId(), 15).isEmpty());
                assertNull(registry.metricHealth().committedAt());
                assertEquals(0, registry.metricHealth().count());
                assertEquals("MISSING", registry.cpu(c.deviceId()).status());
            }
        }
    }

    @Test
    void d01RawZeroScientificAndSubnormalNumbersRemainValid() throws Exception {
        try (var c = open("cpu", "memory", "disk", "network", "tcp")) {
            var original = number(number(raw(c), "cpuPercent", "1e2"), "networkTxBytesPerSec", "5e-324");
            for (var zero : List.of("0", "-0", "-0.0", "-0e-400")) {
                c.peer().send(number(original, "networkRxBytesPerSec", zero + ", \"future\": 1e-400"));
                assertEquals(zero.equals("0") ? "ACCEPTED" : "DUPLICATE", c.peer().read().path("status").asText());
            }
            var row = registry.history(c.deviceId(), 15).getFirst();
            assertEquals(100d, row.cpuPercent());
            assertEquals(0d, row.host().network().rx().bytesPerSec());
            assertEquals(Double.MIN_VALUE, row.host().network().tx().bytesPerSec());
            c.peer().send(replaceOnce(original, "\n}\n", "\n}\n{}"));
            c.peer().expectClosed(1008);
        }
    }

    @Test
    void d01RawUnknownNumbersDoNotAffectIdentity() throws Exception {
        try (var c = open("cpu", "memory", "disk", "network", "tcp")) {
            var original = replaceOnce(raw(c), "\"cpuPercent\"", "\"cpu\\u0050ercent\"");
            var huge = "1e999999999999999999999";
            var nested = "[{\"metrics\":{\"cpuPercent\":" + huge + "},\"networkRxBytesPerSec\":-1}]";
            c.peer().send(replaceOnce(original, "\"metrics\": {", "\"metrics\": {\"future\":" + huge + ","));
            var accepted = c.peer().read();
            assertEquals("ACCEPTED", accepted.path("status").asText());
            assertEquals(4, accepted.size());
            var before = registry.history(c.deviceId(), 15);
            for (var extension : List.of(nested, "")) {
                c.peer().send(extension.isEmpty() ? original : replaceOnce(original, "\"metrics\": {",
                        "\"metrics\": {\"future\":" + extension + ","));
                var ack = c.peer().read();
                assertEquals("DUPLICATE", ack.path("status").asText());
                assertEquals(4, ack.size());
                assertEquals(before, registry.history(c.deviceId(), 15));
            }
            var rows = registry.history(c.deviceId(), 15);
            assertEquals(1, rows.size());
            assertEquals(42.5, rows.getFirst().cpuPercent());
        }
    }

    @Test
    void d01RawZeroIgnoresExponentMagnitude() throws Exception {
        try (var c = open("cpu", "memory", "disk", "network", "tcp")) {
            for (var zero : List.of("0e999999999999999999999", "-0e-999999999999999999999", "0")) {
                var frame = number(number(raw(c), "cpuPercent", zero), "networkTxBytesPerSec", zero);
                c.peer().send(number(frame, "networkRxBytesPerSec", zero));
                assertEquals(zero.startsWith("0e") ? "ACCEPTED" : "DUPLICATE", c.peer().read().path("status").asText());
            }
            var rows = registry.history(c.deviceId(), 15);
            assertEquals(1, rows.size());
            var row = rows.getFirst();
            assertEquals(0d, row.cpuPercent());
            assertEquals(0d, row.host().network().rx().bytesPerSec());
            assertEquals(0d, row.host().network().tx().bytesPerSec());
        }
    }

    @Test
    void d01RawMalformedAndMisplacedNumbersAreRejected() throws Exception {
        for (var field : List.of("\"future\":{\"x\":1,\"x\":2}", "\"future\":1e+",
                "\"future\":01", "\"tcpEstablished\":0e0", "\"cpu\\u0050ercent\":1e-999999999999999999999")) {
            try (var c = open("cpu", "memory", "disk", "network", "tcp")) {
                var frame = replaceOnce(raw(c), "\"tcpEstablished\": 0\n", field + "\n");
                if (field.startsWith("\"cpu")) {
                    frame = replaceOnce(frame, "\"cpuPercent\": 42.5,", "");
                }
                c.peer().send(frame);
                c.peer().expectClosed(1008);
                assertTrue(registry.history(c.deviceId(), 15).isEmpty());
            }
        }
    }
}
