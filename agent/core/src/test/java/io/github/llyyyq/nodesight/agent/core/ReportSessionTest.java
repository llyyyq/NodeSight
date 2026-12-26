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
        var binding = new Binding("https://127.0.0.1:443", "test", device, "dummy");
        var connection = new ReportSession(binding, welcome, new SamplingLane(sampler,
                new MemorySampler(() -> fail()), Runnable::run), 0);
        assertEquals("heartbeat", parse(connection.next(() -> 0)).path("type").asText());
        assertNull(connection.next(() -> 0));
        return connection;
    }

    private String ack(long sequence, String status) {
        return JSON.createObjectNode().put("type", "metricAck").put("sessionId", session)
                .put("sequence", sequence).put("status", status).toString();
    }

    private String push(String state, long epoch) {
        return JSON.createObjectNode().put("type", "deviceState").put("sessionId", session)
                .put("state", state).put("epoch", epoch).toString();
    }

    private String beat(String state, long epoch) {
        return JSON.createObjectNode().put("type", "heartbeatAck").put("state", state).put("epoch", epoch).toString();
    }

    private String permit(long sequence, String status, String state, long epoch) throws Exception {
        return ((com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(ack(sequence, status)))
                .put("state", state).put("epoch", epoch).toString();
    }

    @Test
    void d04LostPushRebasesEvenWhenBothHeartbeatsSayActive() throws Exception {
        var c = open();
        c.receive(beat("ACTIVE"), () -> 0);
        c.next(() -> 5 * SECOND);
        c.next(() -> 10 * SECOND);
        c.receive(beat("ACTIVE", 3), () -> 10 * SECOND);
        assertNull(c.next(() -> 15 * SECOND - 1));
        var point = parse(c.next(() -> 15 * SECOND));
        assertEquals(3, point.path("epoch").asLong());
        assertEquals(2, point.path("sequence").asLong());
    }

    @Test
    void d04OldCenterMustNotStartSampling() throws Exception {
        var c = open();
        assertThrows(Protocol.Incompatible.class, () -> c.receive("{\"type\":\"heartbeatAck\",\"state\":\"ACTIVE\"}", () -> 0));
        assertEquals(0, reads);
    }

    @Test
    void d04ExpiredPermitRestartsInterval() throws Exception {
        var c = open();
        c.receive(beat("ACTIVE"), () -> 0);
        c.next(() -> 5 * SECOND);
        c.receive(permit(1, "PERMIT_EXPIRED", "ACTIVE", 3), () -> 6 * SECOND);
        c.next(() -> 10 * SECOND);
        c.receive(beat("ACTIVE", 3), () -> 10 * SECOND);
        assertNull(c.next(() -> 11 * SECOND - 1));
        assertEquals(2, parse(c.next(() -> 11 * SECOND)).path("sequence").asLong());
    }

    @Test
    void d04PushBeforeFirstAckAndLateReceiptsCannotRollBack() throws Exception {
        var c = open();
        c.receive(push("ACTIVE", 3), () -> SECOND);
        assertEquals(0, reads);
        c.receive(beat("ACTIVE", 3), () -> 2 * SECOND);
        assertEquals(1, reads);
        c.receive(push("ACTIVE", 3), () -> 3 * SECOND);
        assertNull(c.next(() -> 7 * SECOND - 1));
        c.next(() -> 7 * SECOND);
        assertEquals("heartbeat", parse(c.next(() -> 10 * SECOND)).path("type").asText());
        c.receive(push("PAUSED", 4), () -> 10 * SECOND);
        c.receive(push("ACTIVE", 5), () -> 11 * SECOND);
        c.receive(beat("PAUSED", 4), () -> 12 * SECOND);
        c.receive(permit(1, "PAUSED", "PAUSED", 4), () -> 13 * SECOND);
        assertNull(c.next(() -> 16 * SECOND - 1));
        var point = parse(c.next(() -> 16 * SECOND));
        assertEquals(5, point.path("epoch").asLong());
        assertEquals(2, point.path("sequence").asLong());
        assertEquals("heartbeat", parse(c.next(() -> 20 * SECOND)).path("type").asText());
    }

    @Test
    void d04StaleFirstAckDoesNotAuthorizeAndPushCannotConfirmHeartbeat() throws Exception {
        var c = open();
        c.receive(push("ACTIVE", 3), () -> SECOND);
        c.receive(beat("ACTIVE", 1), () -> 2 * SECOND);
        assertEquals(0, reads);
        assertEquals("heartbeat", parse(c.next(() -> 10 * SECOND)).path("type").asText());
        c.receive(push("ACTIVE", 5), () -> 11 * SECOND);
        assertThrows(IOException.class, () -> c.next(() -> 20 * SECOND));
    }

    @Test
    void d04InvalidEpochOrWrongSessionFailsClosed() throws Exception {
        var c = open();
        String valid = beat("ACTIVE", 1);
        for (String value : new String[]{"0", "-1", "1.0", "null", "\"1\"", "9223372036854775808"}) {
            String text = valid.replace("\"epoch\":1", "\"epoch\":" + value);
            assertThrows(Protocol.Incompatible.class, () -> Protocol.epoch(parse(text)));
        }
        assertEquals(Long.MAX_VALUE, Protocol.epoch(parse(beat("ACTIVE", Long.MAX_VALUE))));
        assertThrows(IOException.class, () -> c.receive(push("ACTIVE", 1).replace(session, "other"), () -> 0));
        assertEquals(0, reads);
    }

    @Test
    void d04QueuedControlPrecedesDueSample() throws Exception {
        var c = open();
        c.receive(beat("ACTIVE"), () -> 0);
        var inbox = new Channel.Inbox();
        var socket = (java.net.http.WebSocket) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{java.net.http.WebSocket.class},
                (proxy, method, args) -> null);
        inbox.onText(socket, push("PAUSED", 2), true);
        inbox.onText(socket, push("ACTIVE", 3), true);
        inbox.onText(socket, push("PAUSED", 4), true);
        inbox.drain(c);
        assertNull(c.next(() -> 5 * SECOND));
        assertEquals(2, reads);
        assertNull(inbox.read(0));
    }

    private String beat(String state) {
        return beat(state, 1);
    }

    @Test
    void d04PauseRebaselinesAndReconnectRestartsSequence() throws Exception {
        var connection = open();
        assertEquals(0, reads);
        connection.receive(beat("ACTIVE"), () -> 0);
        assertEquals(1, reads);
        assertNull(connection.next(() -> 5 * SECOND - 1));
        assertEquals(1, parse(connection.next(() -> 5 * SECOND)).path("sequence").asLong());
        connection.receive(permit(1, "PAUSED", "PAUSED", 2), () -> 6 * SECOND);
        assertEquals("heartbeat", parse(connection.next(() -> 10 * SECOND)).path("type").asText());
        connection.receive(beat("PAUSED", 2), () -> 10 * SECOND);
        assertNull(connection.next(() -> 15 * SECOND));
        assertEquals(2, reads);
        connection.next(() -> 20 * SECOND);
        connection.receive(beat("ACTIVE", 3), () -> 20 * SECOND);
        assertEquals(3, reads);
        assertNull(connection.next(() -> 24 * SECOND));
        assertEquals(2, parse(connection.next(() -> 25 * SECOND)).path("sequence").asLong());
        String old = ack(2, "ACCEPTED");
        var fresh = open();
        fresh.receive(beat("ACTIVE"), () -> 0);
        assertEquals(1, parse(fresh.next(() -> 5 * SECOND)).path("sequence").asLong());
        assertThrows(IOException.class, () -> fresh.receive(old, () -> 6 * SECOND));
    }

    @Test
    void d03EveryNonPauseReceiptPreservesNextPeriod() throws Exception {
        for (String status : new String[]{"BUSY", "CONFLICT", "STORAGE_ERROR", "STALE_EXPIRED", "DUPLICATE", "ACCEPTED"}) {
            var connection = open();
            connection.receive(beat("ACTIVE"), () -> 0);
            connection.next(() -> 5 * SECOND);
            connection.receive(ack(1, status), () -> 6 * SECOND);
            assertEquals("heartbeat", parse(connection.next(() -> 10 * SECOND)).path("type").asText());
            connection.receive(beat("ACTIVE"), () -> 10 * SECOND);
            var sample = parse(connection.next(() -> 10 * SECOND));
            assertEquals(2, sample.path("sequence").asLong());
            assertEquals(0, sample.at("/metrics/cpuPercent").asDouble(-1));
            assertThrows(IOException.class, () -> connection.receive(ack(2, "UNKNOWN"), () -> 11 * SECOND));
        }
    }

    @Test
    void d04PolicyCloseStopsRetryAndTemporaryCloseAllowsIt() {
        var policy = new Channel.Inbox();
        policy.onClose(null, 1008, "");
        assertTrue(policy.denied());
        assertThrows(IOException.class, () -> policy.read(0));
        for (int status : new int[]{1011, 1013}) {
            var busy = new Channel.Inbox();
            busy.onClose(null, status, "");
            assertFalse(busy.denied());
            assertThrows(IOException.class, () -> busy.read(0));
        }
    }
}
