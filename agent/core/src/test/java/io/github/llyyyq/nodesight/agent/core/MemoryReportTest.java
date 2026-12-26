package io.github.llyyyq.nodesight.agent.core;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;
import static org.junit.jupiter.api.Assertions.*;

class MemoryReportTest {
    private static final long PERIOD = 5_000_000_000L;
    private static final String BOTH = "[\"cpu\",\"memory\"]";
    private final String id = UUID.randomUUID().toString();
    private final String session = UUID.randomUUID().toString();
    private int reads;
    private long ticks;

    private Binding binding(boolean memory) {
        return new Binding("https://127.0.0.1:443", "cert", id, "dummy",
                memory ? List.of("cpu", "memory") : List.of("cpu"));
    }

    private ReportSession open(Binding local, String capabilities, MemorySampler.Source source) throws Exception {
        var welcome = JSON.createObjectNode().put("type", "connected").put("deviceId", id).put("sessionId", session);
        if (capabilities != null) {
            welcome.set("metricCapabilities", JSON.readTree(capabilities));
        }
        var cpu = new CpuSampler(() -> new CpuSampler.Counters(1, ++ticks, 0));
        var c = new ReportSession(local, welcome.toString(), new SamplingLane(cpu, new MemorySampler(() -> {
            reads++;
            return source.read();
        }), Runnable::run), 0);
        assertEquals("heartbeat", parse(c.next(() -> 0)).path("type").asText());
        c.receive("{\"type\":\"heartbeatAck\",\"state\":\"ACTIVE\",\"epoch\":1}", () -> 0);
        return c;
    }

    @Test
    void d01SharedExampleUsesExactBytes() throws Exception {
        var expected = JSON.readTree(Path.of("../../contracts/examples/metric-v2-memory.json").toFile());
        var sample = metric(expected.path("deviceId").asText(), expected.path("sessionId").asText(), 1, 1,
                Instant.parse(expected.path("sampledAt").asText()), new CpuSampler.Value(42.5),
                new MemorySampler.Value(8589934592L, 2147483648L));
        assertEquals(expected, parse(sample.toString()));
    }

    @Test
    void d01LegacyFileAndExtraServerCapabilitiesCannotGrantMemory(@TempDir Path dir) throws Exception {
        binding(false).save(dir);
        var file = Binding.destination(dir);
        var tree = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(file.toFile());
        tree.remove("capabilities");
        Files.writeString(file, tree.toString());
        var legacy = Binding.load(dir);
        assertEquals(List.of("cpu"), legacy.capabilities());
        for (String caps : new String[]{null, BOTH}) {
            var c = open(legacy, caps, () -> fail("Unauthorized read"));
            assertFalse(c.next(() -> PERIOD).contains("memory"));
        }
        for (String invalid : List.of("null", "[]", "[\"cpu\",\"cpu\"]", "[\"memory\"]", "[\"cpu\",\"disk\"]", "\"cpu\"")) {
            tree.set("capabilities", JSON.readTree(invalid));
            Files.writeString(file, tree.toString());
            assertThrows(IOException.class, () -> Binding.load(dir));
        }
    }

    @Test
    void d03EveryWelcomeMustConfirmLocalScope() throws Exception {
        var local = binding(true);
        open(local, BOTH, () -> fail());
        for (String caps : new String[]{null, "null", "[\"cpu\"]", "[]", "[\"memory\"]", "[\"cpu\",\"memory\",\"cpu\"]"}) {
            assertThrows(Incompatible.class, () -> open(local, caps, () -> fail()));
        }
        assertEquals(0, reads);
    }

    @Test
    void d02PartialReadStillReportsCpu() throws Exception {
        var partial = parse(open(binding(true), BOTH, () -> new MemorySampler.TotalOnly(8192)).next(() -> PERIOD));
        assertEquals(8192, partial.at("/metrics/memoryTotalBytes").longValue());
        assertEquals("UNAVAILABLE", partial.at("/missingReasons/memoryAvailableBytes").textValue());
        assertFalse(partial.path("metrics").has("memoryAvailableBytes"));
        for (var missing : MemorySampler.Missing.values()) {
            var point = parse(open(binding(true), BOTH, () -> missing).next(() -> PERIOD));
            assertEquals(0, point.at("/metrics/cpuPercent").asDouble(-1));
            assertEquals(1, point.path("metrics").size());
            assertEquals(missing == MemorySampler.Missing.DENIED ? "PERMISSION_DENIED" : "UNAVAILABLE",
                    point.at("/missingReasons/memory").textValue());
        }
    }

    @Test
    void d02IndependentMissingReasonsAndFullWidthValues() throws Exception {
        var both = metric(id, session, 1, 1, Instant.EPOCH, CpuSampler.Missing.INVALID_INTERVAL,
                MemorySampler.Missing.DENIED);
        assertEquals("NO_INTERVAL", both.at("/missingReasons/cpuPercent").textValue());
        assertEquals("PERMISSION_DENIED", both.at("/missingReasons/memory").textValue());
        var point = metric(id, session, 1, 2, Instant.EPOCH, CpuSampler.Missing.DENIED,
                new MemorySampler.Value(Long.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE, point.at("/metrics/memoryAvailableBytes").longValue());
        assertFalse(point.path("metrics").has("memoryUsedPercent"));
        var failed = open(binding(true), BOTH, () -> { throw new IOException("private path"); });
        String text = failed.next(() -> PERIOD);
        assertFalse(text.contains("private path"));
        assertEquals("UNAVAILABLE", parse(text).at("/missingReasons/memory").textValue());
    }

    @Test
    void d04MemoryOnlyAtActiveIntervalEnd() throws Exception {
        var c = open(binding(true), BOTH, () -> new MemorySampler.Value(8192, 0));
        assertNull(c.next(() -> PERIOD - 1));
        assertEquals(0, reads);
        assertEquals(0, parse(c.next(() -> PERIOD)).at("/metrics/memoryAvailableBytes").asLong(-1));
        var push = JSON.createObjectNode().put("type", "deviceState").put("sessionId", session);
        c.receive(push.put("epoch", 2).put("state", "PAUSED").toString(), () -> PERIOD + 1);
        assertEquals("heartbeat", parse(c.next(() -> 2 * PERIOD)).path("type").asText());
        assertNull(c.next(() -> 2 * PERIOD));
        c.receive(push.put("epoch", 3).put("state", "ACTIVE").toString(), () -> 2 * PERIOD);
        assertNull(c.next(() -> 3 * PERIOD - 1));
        assertEquals(1, reads);
        JsonNode next = parse(c.next(() -> 3 * PERIOD));
        assertEquals(2, reads);
        assertEquals(3, next.path("epoch").intValue());
        assertEquals(2, next.path("sequence").intValue());
    }
}
