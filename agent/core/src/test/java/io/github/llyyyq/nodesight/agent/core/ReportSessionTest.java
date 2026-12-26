package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.UUID;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;
import static org.junit.jupiter.api.Assertions.*;

class ReportSessionTest {
    private static final long SECOND = 1_000_000_000L;
    private final String device = UUID.randomUUID().toString();
    private String session;
    private int reads;
    private final CpuSampler sampler = new CpuSampler(() -> new CpuSampler.Counters(1, ++reads, 1));

    private ReportSession open() throws Exception {
        session = UUID.randomUUID().toString();
        String welcome = JSON.createObjectNode().put("type", "connected").put("sessionId", session)
                .put("deviceId", device).toString();
        var connection = new ReportSession(device, welcome, sampler, 0);
        assertEquals("heartbeat", parse(connection.next(0)).path("type").asText());
        assertNull(connection.next(0));
        return connection;
    }

    private String ack(long sequence, String status) {
        return JSON.createObjectNode().put("type", "metricAck").put("sessionId", session)
                .put("sequence", sequence).put("status", status).toString();
    }

    private String beat(String state) {
        return JSON.createObjectNode().put("type", "heartbeatAck").put("state", state).toString();
    }

    @Test
    void d04PauseRebaselinesAndReconnectRestartsSequence() throws Exception {
        var connection = open();
        assertEquals(0, reads);
        connection.receive(beat("ACTIVE"), 0);
        assertEquals(1, reads);
        assertNull(connection.next(5 * SECOND - 1));
        assertEquals(1, parse(connection.next(5 * SECOND)).path("sequence").asLong());
        connection.receive(ack(1, "PAUSED"), 6 * SECOND);
        assertEquals("heartbeat", parse(connection.next(10 * SECOND)).path("type").asText());
        connection.receive(beat("PAUSED"), 10 * SECOND);
        assertNull(connection.next(15 * SECOND));
        assertEquals(2, reads);
        connection.next(20 * SECOND);
        connection.receive(beat("ACTIVE"), 20 * SECOND);
        assertEquals(3, reads);
        assertNull(connection.next(24 * SECOND));
        assertEquals(2, parse(connection.next(25 * SECOND)).path("sequence").asLong());
        String old = ack(2, "ACCEPTED");
        var fresh = open();
        fresh.receive(beat("ACTIVE"), 0);
        assertEquals(1, parse(fresh.next(5 * SECOND)).path("sequence").asLong());
        assertThrows(IOException.class, () -> fresh.receive(old, 6 * SECOND));
    }

    @Test
    void d03EveryNonPauseReceiptPreservesNextPeriod() throws Exception {
        for (String status : new String[]{"BUSY", "CONFLICT", "STORAGE_ERROR", "STALE_EXPIRED", "DUPLICATE", "ACCEPTED"}) {
            var connection = open();
            connection.receive(beat("ACTIVE"), 0);
            connection.next(5 * SECOND);
            connection.receive(ack(1, status), 6 * SECOND);
            assertEquals("heartbeat", parse(connection.next(10 * SECOND)).path("type").asText());
            connection.receive(beat("ACTIVE"), 10 * SECOND);
            var sample = parse(connection.next(10 * SECOND));
            assertEquals(2, sample.path("sequence").asLong());
            assertEquals(0, sample.at("/metrics/cpuPercent").asDouble(-1));
            assertThrows(IOException.class, () -> connection.receive(ack(2, "UNKNOWN"), 11 * SECOND));
        }
    }

    @Test
    void d04PolicyCloseStopsRetryAndTemporaryCloseAllowsIt() {
        var policy = new Channel.Inbox();
        policy.onClose(null, 1008, "");
        assertTrue(policy.denied());
        assertThrows(IOException.class, () -> policy.read(0));
        var busy = new Channel.Inbox();
        busy.onClose(null, 1013, "");
        assertFalse(busy.denied());
        assertThrows(IOException.class, () -> busy.read(0));
    }
}
