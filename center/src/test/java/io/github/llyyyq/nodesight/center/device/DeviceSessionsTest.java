package io.github.llyyyq.nodesight.center.device;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import static io.github.llyyyq.nodesight.center.device.HeartbeatStatus.ONLINE;
import static io.github.llyyyq.nodesight.center.device.HeartbeatStatus.REPORT_TIMEOUT;
import static io.github.llyyyq.nodesight.center.device.HeartbeatStatus.WAITING_FOR_HEARTBEAT;
import static org.junit.jupiter.api.Assertions.*;

class DeviceSessionsTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private final AtomicLong nanos = new AtomicLong();
    private final AtomicLong wallOffsetSeconds = new AtomicLong();
    private final DeviceSessions sessions = new DeviceSessions(nanos::get, new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return Clock.fixed(instant(), zone);
        }

        @Override
        public Instant instant() {
            return START.plusNanos(nanos.get()).plusSeconds(wallOffsetSeconds.get());
        }
    });

    @Test
    void d03LateDisconnectLeavesReplacementOnline() {
        var a = sessions.connect("one");
        var b = sessions.connect("one");
        assertNotEquals(a.sessionId(), b.sessionId());
        assertTrue(sessions.heartbeat(b));
        nanos.set(TimeUnit.SECONDS.toNanos(10));
        assertFalse(sessions.disconnect(a));
        assertEquals(new DeviceSessions.Snapshot(b.sessionId(), START, ONLINE), sessions.snapshot("one"));
    }

    @Test
    void d03LateHeartbeatCannotPostponeTimeout() {
        var a = sessions.connect("one");
        var b = sessions.connect("one");
        assertTrue(sessions.heartbeat(b));
        nanos.set(TimeUnit.SECONDS.toNanos(20));
        assertFalse(sessions.heartbeat(a));
        assertEquals(START, sessions.snapshot("one").lastHeartbeatAt());
        nanos.set(TimeUnit.SECONDS.toNanos(30));
        assertEquals(REPORT_TIMEOUT, sessions.snapshot("one").status());
    }

    @Test
    void d02TimesOutAtExactlyThirtySeconds() {
        nanos.set(TimeUnit.SECONDS.toNanos(-1));
        var a = sessions.connect("one");
        assertTrue(sessions.heartbeat(a));

        nanos.set(0);
        var b = sessions.connect("one");
        assertEquals(new DeviceSessions.Snapshot(b.sessionId(), START.minusSeconds(1), WAITING_FOR_HEARTBEAT),
                sessions.snapshot("one"));
        assertTrue(sessions.heartbeat(b));
        assertEquals(new DeviceSessions.Snapshot(b.sessionId(), START, ONLINE), sessions.snapshot("one"));

        nanos.set(TimeUnit.MILLISECONDS.toNanos(29_999));
        assertEquals(ONLINE, sessions.snapshot("one").status());
        nanos.set(TimeUnit.SECONDS.toNanos(30));
        assertEquals(REPORT_TIMEOUT, sessions.snapshot("one").status());
    }

    @Test
    void d02WallClockJumpsDoNotChangeTimeout() {
        var session = sessions.connect("one");
        assertTrue(sessions.heartbeat(session));
        wallOffsetSeconds.set(3600);
        nanos.set(TimeUnit.SECONDS.toNanos(29));
        assertEquals(ONLINE, sessions.snapshot("one").status());
        wallOffsetSeconds.set(-3600);
        nanos.set(TimeUnit.SECONDS.toNanos(30));
        assertEquals(new DeviceSessions.Snapshot(session.sessionId(), START, REPORT_TIMEOUT),
                sessions.snapshot("one"));
    }

    @Test
    void d02HeartbeatRestoresTimedOutSession() {
        var b = sessions.connect("one");
        assertTrue(sessions.heartbeat(b));
        nanos.set(TimeUnit.SECONDS.toNanos(31));
        assertEquals(REPORT_TIMEOUT, sessions.snapshot("one").status());
        assertTrue(sessions.heartbeat(b));
        assertEquals(new DeviceSessions.Snapshot(b.sessionId(), START.plusSeconds(31), ONLINE),
                sessions.snapshot("one"));
    }

    @Test
    void d03DisconnectAndReconnectKeepHistoryUntilNextHeartbeat() {
        var a = sessions.connect("one");
        assertTrue(sessions.heartbeat(a));
        assertTrue(sessions.disconnect(a));
        assertFalse(sessions.disconnect(a));
        assertFalse(sessions.heartbeat(a));
        assertEquals(new DeviceSessions.Snapshot(null, START, WAITING_FOR_HEARTBEAT), sessions.snapshot("one"));
        var b = sessions.connect("one");
        assertEquals(new DeviceSessions.Snapshot(b.sessionId(), START, WAITING_FOR_HEARTBEAT),
                sessions.snapshot("one"));
        nanos.set(TimeUnit.SECONDS.toNanos(30));
        assertEquals(REPORT_TIMEOUT, sessions.snapshot("one").status());
        assertTrue(sessions.heartbeat(b));
        assertEquals(ONLINE, sessions.snapshot("one").status());
    }

    @Test
    void d02OnlyDeviceWithHeartbeatCanTimeOut() {
        assertEquals(new DeviceSessions.Snapshot(null, null, WAITING_FOR_HEARTBEAT), sessions.snapshot("unknown"));
        var one = sessions.connect("one");
        var two = sessions.connect("two");
        assertTrue(sessions.heartbeat(one));
        nanos.set(TimeUnit.SECONDS.toNanos(60));
        assertEquals(REPORT_TIMEOUT, sessions.snapshot("one").status());
        assertEquals(new DeviceSessions.Snapshot(two.sessionId(), null, WAITING_FOR_HEARTBEAT),
                sessions.snapshot("two"));
    }

    @Test
    void d03ConcurrentReplacementSurvivesOldCallbacks() throws Exception {
        var a = sessions.connect("one");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var replacement = pool.submit(() -> {
                start.await();
                return sessions.connect("one");
            });
            var heartbeat = pool.submit(() -> {
                start.await();
                return sessions.heartbeat(a);
            });
            var disconnect = pool.submit(() -> {
                start.await();
                return sessions.disconnect(a);
            });
            start.countDown();
            var b = replacement.get(5, TimeUnit.SECONDS);
            boolean accepted = heartbeat.get(5, TimeUnit.SECONDS);
            disconnect.get(5, TimeUnit.SECONDS);
            assertEquals(new DeviceSessions.Snapshot(b.sessionId(), accepted ? START : null, WAITING_FOR_HEARTBEAT),
                    sessions.snapshot("one"));
            assertTrue(sessions.heartbeat(b));
        }
    }

    @Test
    void rejectsMissingDeviceIds() {
        for (String id : new String[] {null, "", "  "}) {
            assertThrows(IllegalArgumentException.class, () -> sessions.connect(id));
            assertThrows(IllegalArgumentException.class, () -> sessions.snapshot(id));
        }
    }
}
