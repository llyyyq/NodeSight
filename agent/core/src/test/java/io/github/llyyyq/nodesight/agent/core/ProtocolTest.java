package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ProtocolTest {
    @Test
    void sharedSampleAndMissingValues() throws Exception {
        var expected = Protocol.JSON.readTree(Path.of("../../contracts/examples/metric-v1.json").toFile());
        var id = UUID.randomUUID().toString();
        var session = UUID.randomUUID().toString();
        ((com.fasterxml.jackson.databind.node.ObjectNode) expected).put("deviceId", id).put("sessionId", session);
        var time = Instant.parse(expected.get("sampledAt").asText());
        var encoded = Protocol.metric(id, session, 1, time, new CpuSampler.Value(42.5)).toString();
        assertEquals(expected, Protocol.parse(encoded));
        assertEquals(0, Protocol.metric(id, session, 2, time, new CpuSampler.Value(0))
                .at("/metrics/cpuPercent").doubleValue());
        for (var reason : CpuSampler.Missing.values()) {
            var message = Protocol.metric(id, session, 3, time, reason);
            assertTrue(message.path("metrics").isObject());
            assertFalse(message.path("metrics").has("cpuPercent"));
            assertTrue(message.at("/missingReasons/cpuPercent").isTextual());
        }
        assertThrows(IllegalArgumentException.class,
                () -> Protocol.metric(id, session, 4, time, new CpuSampler.Value(Double.NaN)));
        for (String text : new String[]{"null", "{}", "{\"version\":2}", "{\"version\":null}", "{}{}",
                "{\"type\":1,\"type\":2}"}) {
            assertThrows(java.io.IOException.class, () -> Protocol.field(Protocol.parse(text), "type"));
        }
        ((com.fasterxml.jackson.databind.node.ObjectNode) expected).put("version", 2);
        assertThrows(java.io.IOException.class, () -> Protocol.parse(expected.toString()));
    }
}
