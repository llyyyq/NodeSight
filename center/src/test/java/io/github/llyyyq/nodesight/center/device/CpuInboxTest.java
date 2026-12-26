package io.github.llyyyq.nodesight.center.device;

import io.github.llyyyq.nodesight.center.device.DeviceSessions.Session;
import io.github.llyyyq.nodesight.center.telemetry.CpuSample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static io.github.llyyyq.nodesight.center.device.DeviceAccess.MetricResult.*;
import static org.junit.jupiter.api.Assertions.*;

class CpuInboxTest {
    @TempDir Path dir;
    private final Instant now = Instant.parse("2026-12-26T01:00:00Z");
    private final Session a = new Session("a", UUID.randomUUID());
    private final Session b = new Session("b", UUID.randomUUID());
    private final CountDownLatch inserting = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    // 第一次写入在事务初检后读取留存边界，此时允许精确插入权限变更。
    private final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }

        public Instant instant() {
            if (inserting.getCount() != 0) {
                inserting.countDown();
                assertDoesNotThrow(() -> assertTrue(release.await(5, TimeUnit.SECONDS)));
            }
            return now;
        }
    };

    @Test
    void d04AuthorizationPreemptsWaitingWorkAndFailedDeviceDoesNotBlockNext() throws Exception {
        release.countDown();
        var path = dir.resolve("state.db");
        try (var inbox = new CpuInbox(path, clock, System::nanoTime);
             var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + path);
             var sql = db.createStatement()) {
            inbox.attach(a, true);
            inbox.attach(b, true);
            sql.execute("""
                    CREATE TRIGGER fail_one BEFORE INSERT ON cpu_point WHEN NEW.seq=1
                    BEGIN SELECT RAISE(ABORT,'test'); END
                    """);
            inbox.authorizing(true);
            var failed = inbox.offer(a, point(a, 1), 1);
            var ok = inbox.offer(b, point(b, 2), 2);
            assertFalse(inserting.await(100, TimeUnit.MILLISECONDS));
            inbox.authorizing(false);
            assertEquals(STORAGE_ERROR, failed.get(3, TimeUnit.SECONDS));
            assertEquals(ACCEPTED, ok.get(3, TimeUnit.SECONDS));
            assertNull(inbox.view("a", true).percent());
            assertTrue(inbox.history("a", 15).isEmpty());
            assertEquals(1, inbox.history("b", 15).size());
        }
    }

    private CpuSample point(Session session, int sequence) {
        return new CpuSample(session.deviceId(), session.sessionId().toString(), sequence, now, now, 10d, null);
    }

    @Test
    void d04PauseResumeBetweenCheckAndCommitInvalidatesQueuedAndInFlight() throws Exception {
        try (var inbox = new CpuInbox(dir.resolve("state.db"), clock, System::nanoTime)) {
            inbox.attach(a, true);
            inbox.attach(b, true);
            var first = inbox.offer(a, point(a, 1), 0);
            assertTrue(inserting.await(3, TimeUnit.SECONDS));
            var queued = inbox.offer(a, point(a, 2), 1);
            var other = inbox.offer(b, point(b, 1), 2);
            try {
                assertFalse(first.isDone());
                inbox.change("a", null, false);
                inbox.change("a", null, true);
            } finally {
                release.countDown();
            }
            assertEquals(PAUSED, first.get(3, TimeUnit.SECONDS));
            assertEquals(PAUSED, queued.get(3, TimeUnit.SECONDS));
            assertEquals(ACCEPTED, other.get(3, TimeUnit.SECONDS));
            assertTrue(inbox.history("a", 15).isEmpty());
            assertNull(inbox.view("a", true).percent());
            assertEquals(1, inbox.history("b", 15).size());
            assertEquals(ACCEPTED, inbox.offer(a, point(a, 3), 3).get(3, TimeUnit.SECONDS));
            inbox.change("a", a, false);
            assertEquals(REJECTED, inbox.offer(a, point(a, 4), 4).join());
            assertEquals(java.util.List.of(point(a, 3)), inbox.history("a", 15));
        }
    }

    @Test
    void d03ReplacementDuringTransactionRollsBackAndOldDisconnectIsHarmless() throws Exception {
        try (var inbox = new CpuInbox(dir.resolve("state.db"), clock, System::nanoTime)) {
            inbox.attach(a, true);
            var pending = inbox.offer(a, point(a, 1), 0);
            assertTrue(inserting.await(3, TimeUnit.SECONDS));
            var next = new Session("a", UUID.randomUUID());
            try {
                inbox.change("a", a, false);
                inbox.attach(next, true);
                inbox.change("a", a, false);
            } finally {
                release.countDown();
            }
            assertEquals(REJECTED, pending.get(3, TimeUnit.SECONDS));
            assertEquals(ACCEPTED, inbox.offer(next, point(next, 1), 1).get(3, TimeUnit.SECONDS));
            assertEquals(java.util.List.of(point(next, 1)), inbox.history("a", 15));
        }
    }
}
