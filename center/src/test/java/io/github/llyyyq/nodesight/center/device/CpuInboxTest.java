package io.github.llyyyq.nodesight.center.device;

import io.github.llyyyq.nodesight.center.device.DeviceSessions.Session;
import io.github.llyyyq.nodesight.center.telemetry.CpuSample;
import io.github.llyyyq.nodesight.center.telemetry.CpuHistory;
import io.github.llyyyq.nodesight.center.telemetry.MetricStore;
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
    void d05FailedObservationCannotChangeCommitOrReply() throws Exception {
        var path = dir.resolve("observation.db");
        var storageTime = Clock.fixed(now, ZoneOffset.UTC);
        var unavailable = new Clock() {
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return this; }
            public Instant instant() { throw new IllegalStateException(); }
        };
        try (var inbox = new CpuInbox(new CpuHistory(path, storageTime, p -> true), unavailable,
                () -> { throw new IllegalStateException(); })) {
            inbox.attach(a, true);
            var point = point(a, 1);
            assertEquals(ACCEPTED, inbox.offer(a, point, 0).get(3, TimeUnit.SECONDS).status());
            assertEquals(DUPLICATE, inbox.offer(a, point, 0).get(3, TimeUnit.SECONDS).status());
        }
        try (var history = new CpuHistory(path, storageTime, p -> true)) {
            assertEquals(java.util.List.of(point(a, 1)), history.history("a", Instant.EPOCH, now));
        }
    }

    @Test
    void d03InjectedStorageClosesExactlyOnceAfterQueueCancellation() {
        var closes = new java.util.concurrent.atomic.AtomicInteger();
        MetricStore store = new MetricStore() {
            public Result append(CpuSample point, java.util.concurrent.locks.Lock lock,
                                 java.util.function.BooleanSupplier current, Runnable publish) {
                return fail("cancelled work reached storage");
            }

            public java.util.List<CpuSample> history(String device, Instant from, Instant to) {
                return java.util.List.of();
            }

            public int cleanup(int limit) { return 0; }
            public int pruneSessions(java.util.function.BiPredicate<String, String> active) { return 0; }
            public void close() { closes.incrementAndGet(); }
        };
        var inbox = new CpuInbox(store, clock, System::nanoTime);
        try (inbox) {
            inbox.attach(a, true);
            inbox.authorizing(true);
            var waiting = inbox.offer(a, point(a, 1), 0);
            inbox.close();
            assertEquals(REJECTED, waiting.join().status());
            assertEquals(REJECTED, inbox.offer(a, point(a, 2), 1).join().status());
            // 迟到的断连不应发现已拒绝的积压，再向已关闭的执行器提交清理任务。
            inbox.change("a", a, null, () -> true);
        }
        assertEquals(1, closes.get());
    }

    @Test
    void d03CloseRejectsWaitingJobsAndLetsInFlightCommitBeforeStorageCloses() throws Exception {
        var path = dir.resolve("close.db");
        try (var inbox = new CpuInbox(new CpuHistory(path, clock, p -> true), clock, System::nanoTime);
             var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            inbox.attach(a, true);
            inbox.attach(b, true);
            var first = inbox.offer(a, point(a, 1), 0);
            assertTrue(inserting.await(3, TimeUnit.SECONDS));
            var queued = inbox.offer(a, point(a, 2), 1);
            var other = inbox.offer(b, point(b, 1), 2);
            assertEquals(3, inbox.health().pending());
            assertEquals(2, inbox.health().maxPending());
            var closing = executor.submit(inbox::close);
            try {
                assertEquals(REJECTED, queued.get(3, TimeUnit.SECONDS).status());
                assertEquals(REJECTED, other.get(3, TimeUnit.SECONDS).status());
                assertFalse(first.isDone());
                assertFalse(closing.isDone());
                assertEquals(1, inbox.health().pending());
            } finally {
                release.countDown();
            }
            closing.get(3, TimeUnit.SECONDS);
            assertEquals(0, inbox.health().pending());
            assertEquals(ACCEPTED, first.get(3, TimeUnit.SECONDS).status());
        }
        try (var history = new CpuHistory(path, clock, p -> true)) {
            assertEquals(java.util.List.of(point(a, 1)), history.history("a", Instant.EPOCH, now));
            assertTrue(history.history("b", Instant.EPOCH, now).isEmpty());
        }
    }

    @Test
    void d04AuthorizationPreemptsWaitingWorkAndFailedDeviceDoesNotBlockNext() throws Exception {
        release.countDown();
        var path = dir.resolve("state.db");
        try (var inbox = new CpuInbox(new CpuHistory(path, clock, p -> true), clock, System::nanoTime);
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
            assertEquals(STORAGE_ERROR, failed.get(3, TimeUnit.SECONDS).status());
            assertEquals(ACCEPTED, ok.get(3, TimeUnit.SECONDS).status());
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
        try (var inbox = new CpuInbox(new CpuHistory(dir.resolve("state.db"), clock, p -> true),
                clock, System::nanoTime)) {
            inbox.attach(a, true);
            inbox.attach(b, true);
            var first = inbox.offer(a, point(a, 1), 0);
            assertTrue(inserting.await(3, TimeUnit.SECONDS));
            var queued = inbox.offer(a, point(a, 2), 1);
            var other = inbox.offer(b, point(b, 1), 2);
            try {
                assertFalse(first.isDone());
                inbox.change("a", null, new DeviceAccess.Permission(DeviceAccess.State.PAUSED, 2), () -> true);
                inbox.change("a", null, new DeviceAccess.Permission(DeviceAccess.State.ACTIVE, 3), () -> true);
            } finally {
                release.countDown();
            }
            assertEquals(PERMIT_EXPIRED, first.get(3, TimeUnit.SECONDS).status());
            assertEquals(PAUSED, queued.get(3, TimeUnit.SECONDS).status());
            assertEquals(ACCEPTED, other.get(3, TimeUnit.SECONDS).status());
            assertTrue(inbox.history("a", 15).isEmpty());
            assertNull(inbox.view("a", true).percent());
            assertEquals(1, inbox.history("b", 15).size());
            var resumed = new CpuSample("a", a.sessionId().toString(), 3, now, now, 10d, null, 3);
            assertEquals(ACCEPTED, inbox.offer(a, resumed, 3).get(3, TimeUnit.SECONDS).status());
            inbox.change("a", a, null, () -> true);
            assertEquals(REJECTED, inbox.offer(a, point(a, 4), 4).join().status());
            assertEquals(java.util.List.of(resumed), inbox.history("a", 15));
        }
    }

    @Test
    void d03ReplacementDuringTransactionRollsBackAndOldDisconnectIsHarmless() throws Exception {
        try (var inbox = new CpuInbox(new CpuHistory(dir.resolve("state.db"), clock, p -> true),
                clock, System::nanoTime)) {
            inbox.attach(a, true);
            var pending = inbox.offer(a, point(a, 1), 0);
            assertTrue(inserting.await(3, TimeUnit.SECONDS));
            var next = new Session("a", UUID.randomUUID());
            try {
                inbox.change("a", a, null, () -> true);
                inbox.attach(next, true);
                inbox.change("a", a, null, () -> true);
            } finally {
                release.countDown();
            }
            assertEquals(REJECTED, pending.get(3, TimeUnit.SECONDS).status());
            assertEquals(ACCEPTED, inbox.offer(next, point(next, 1), 1).get(3, TimeUnit.SECONDS).status());
            assertEquals(java.util.List.of(point(next, 1)), inbox.history("a", 15));
        }
    }
}
