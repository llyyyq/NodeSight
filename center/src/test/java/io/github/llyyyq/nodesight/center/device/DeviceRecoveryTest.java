package io.github.llyyyq.nodesight.center.device;

import io.github.llyyyq.nodesight.center.telemetry.CpuSample;
import io.github.llyyyq.nodesight.center.telemetry.Memory;
import io.github.llyyyq.nodesight.center.telemetry.HostMetrics;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.github.llyyyq.nodesight.center.device.DeviceAccess.State.*;
import static io.github.llyyyq.nodesight.center.device.HeartbeatStatus.*;
import static org.junit.jupiter.api.Assertions.*;
import static java.util.concurrent.TimeUnit.SECONDS;

class DeviceRecoveryTest {
    @TempDir
    Path directory;

    private final AtomicLong nanos = new AtomicLong(123);
    private final Instant start = Instant.parse("2026-01-02T00:00:00Z");
    private volatile CountDownLatch received;
    private final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        public Instant instant() {
            if (received != null) {
                received.countDown();
            }
            return start.plusNanos(nanos.get());
        }
    };

    private CpuSample point(DeviceSessions.Session s, long seq, Double value) {
        return new CpuSample(s.deviceId(), s.sessionId().toString(),
                seq, clock.instant(), clock.instant(), value, value == null
                ? CpuSample.Missing.NO_INTERVAL : null);
    }

    @Test
    void cpuFailedAndRepeatedTransitionsKeepPermissionAndNeverPush() throws Exception {
        try (var registry = open();
             var db = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("devices.db"));
             var sql = db.createStatement()) {
            var device = bind(registry);
            var id = device.deviceId();
            var pushed = new java.util.ArrayList<DeviceAccess.Permission>();
            var session = registry.connect(id, device.credential(), () -> {}, pushed::add).orElseThrow();
            assertFalse(registry.resume(id));
            assertTrue(registry.pause(id));
            assertFalse(registry.pause(id));
            sql.execute("CREATE TRIGGER blocked BEFORE UPDATE OF state ON devices BEGIN SELECT RAISE(ABORT,'fail'); END");
            assertThrows(IllegalStateException.class, () -> registry.resume(id));
            var paused = new DeviceAccess.Permission(PAUSED, 2);
            assertEquals(paused, registry.heartbeatPermission(session, clock.instant(), nanos.get()).orElseThrow());
            assertEquals(paused, registry.metric(session, point(session, 1, 9d), 0).join().permission());
            assertTrue(registry.history(id, 15).isEmpty());
            sql.execute("DROP TRIGGER blocked");
            assertTrue(registry.resume(id));
            assertFalse(registry.resume(id));
            var active = new DeviceAccess.Permission(ACTIVE, 3);
            assertEquals(List.of(paused, active), pushed);
            assertEquals(active, registry.heartbeatPermission(session, clock.instant(), nanos.get()).orElseThrow());
            var next = connect(registry, device);
            assertEquals(1, registry.heartbeatPermission(next, clock.instant(), nanos.get()).orElseThrow().epoch());
        }
    }

    @Test
    void d05CountsRespectAuthorizationReplacementAndRestart() throws Exception {
        DeviceAccess.Registration a, b;
        try (var registry = open()) {
            a = bind(registry);
            b = bind(registry);
            var original = connect(registry, a);
            var second = connect(registry, b);
            assertEquals(new DeviceSessions.Counts(2, 0, 0), registry.sessionCounts());
            registry.heartbeat(original);
            registry.heartbeat(second);
            assertTrue(registry.pause(b.deviceId()));
            assertEquals(new DeviceSessions.Counts(2, 1, 0), registry.sessionCounts());
            var current = connect(registry, a);
            registry.disconnect(original);
            assertEquals(new DeviceSessions.Counts(2, 0, 0), registry.sessionCounts());
            registry.heartbeat(current);
            registry.disconnect(current);
            assertEquals(new DeviceSessions.Counts(1, 0, 0), registry.sessionCounts());
        }
        try (var registry = open()) {
            nanos.addAndGet(SECONDS.toNanos(45));
            registry.markReady();
            assertEquals(new DeviceSessions.Counts(0, 0, 1), registry.sessionCounts());
            assertTrue(registry.resume(b.deviceId()));
            assertEquals(new DeviceSessions.Counts(0, 0, 2), registry.sessionCounts());
            nanos.addAndGet(SECONDS.toNanos(30) - 1);
            registry.heartbeat(connect(registry, a));
            assertEquals(new DeviceSessions.Counts(1, 1, 1), registry.sessionCounts());
            nanos.incrementAndGet();
            assertEquals(new DeviceSessions.Counts(1, 1, 0), registry.sessionCounts());
            assertTrue(registry.revoke(a.deviceId()));
            assertEquals(new DeviceSessions.Counts(0, 0, 0), registry.sessionCounts());
        }
    }

    @Test
    void d05CommitUtcAndLatencyUseDifferentClocksAndResetOnRestart() throws Exception {
        String id;
        try (var registry = open();
             var db = DriverManager.getConnection("jdbc:sqlite:" + database());
             var sql = db.createStatement()) {
            var device = bind(registry);
            id = device.deviceId();
            var session = connect(registry, device);
            var first = point(session, 1, 0d);
            long received = nanos.get();
            nanos.addAndGet(SECONDS.toNanos(2));
            var committed = clock.instant();
            assertEquals(DeviceAccess.MetricResult.ACCEPTED, registry.metric(session, first, received).get().status());
            assertEquals(SECONDS.toNanos(2), registry.metricHealth().maxNanos());
            assertEquals(committed, registry.metricHealth().committedAt());
            nanos.addAndGet(SECONDS.toNanos(1));
            assertEquals(DeviceAccess.MetricResult.DUPLICATE, registry.metric(session, first, nanos.get()).get().status());
            assertEquals(DeviceAccess.MetricResult.CONFLICT,
                    registry.metric(session, point(session, 1, 1d), nanos.get()).get().status());
            sql.execute("CREATE TRIGGER busy BEFORE INSERT ON cpu_point BEGIN SELECT RAISE(ABORT,'failed'); END");
            assertEquals(DeviceAccess.MetricResult.STORAGE_ERROR,
                    registry.metric(session, point(session, 2, 1d), nanos.get()).get().status());
            var stats = registry.metricHealth();
            assertEquals(committed, stats.committedAt());
            assertEquals(3, stats.count());
            assertEquals(1, stats.errors());
            assertTrue(stats.recentError());
        }
        try (var registry = open()) {
            assertEquals(1, registry.history(id, 15).size());
            var stats = registry.metricHealth();
            assertNull(stats.committedAt());
            assertEquals(0, stats.errors());
            assertEquals(0, stats.count());
        }
    }

    @Test
    void d02CpuOnlyCannotExtendTheLastCompleteMemoryReading() throws Exception {
        try (var registry = open()) {
            var device = bind(registry);
            var session = connect(registry, device);
            registry.heartbeat(session);
            send(registry, session, 1, 1, 0d, new Memory(8L, 0L, null));
            nanos.addAndGet(SECONDS.toNanos(15));
            send(registry, session, 2, 1, 1d, Memory.NONE);
            assertEquals("FRESH", registry.cpu(device.deviceId()).memoryStatus());
            nanos.incrementAndGet();
            var view = registry.cpu(device.deviceId());
            assertEquals("STALE", view.memoryStatus());
            assertEquals(Memory.NONE, view.memory());
            assertEquals("FRESH", view.status());
        }
    }

    @Test
    void d02IndependentFreshnessIgnoresLateSamplesAndNeverRevivesEarlierEpoch() throws Exception {
        var complete = new Memory(8L, 2L, null);
        var partial = new Memory(16L, null, Memory.Missing.UNAVAILABLE);
        var absent = new Memory(null, null, Memory.Missing.PERMISSION_DENIED);
        DeviceAccess.Registration device;
        try (var registry = open()) {
            device = bind(registry);
            var id = device.deviceId();
            var session = connect(registry, device);
            registry.heartbeat(session);
            long origin = nanos.get();
            send(registry, session, 1, 1, 0d, partial);
            assertEquals("MISSING", registry.cpu(id).memoryStatus());
            assertNull(registry.cpu(id).lastMemoryAt());
            nanos.set(origin + SECONDS.toNanos(5));
            send(registry, session, 2, 1, null, complete);
            var first = clock.instant();
            nanos.set(origin + SECONDS.toNanos(15) + 1);
            send(registry, session, 4, 1, null, absent);
            send(registry, session, 3, 1, 99d, new Memory(1L, 0L, null));
            assertEquals("STALE", registry.cpu(id).status());
            assertEquals(0d, registry.cpu(id).percent());
            assertEquals("FRESH", registry.cpu(id).memoryStatus());
            assertEquals(absent, registry.cpu(id).memory());
            assertEquals(first, registry.cpu(id).lastMemoryAt());
            nanos.set(origin + SECONDS.toNanos(20));
            registry.heartbeat(session);
            send(registry, session, 5, 1, 88d, partial);
            assertEquals("FRESH", registry.cpu(id).memoryStatus());
            nanos.incrementAndGet();
            assertEquals("STALE", registry.cpu(id).memoryStatus());
            assertEquals("FRESH", registry.cpu(id).status());
            send(registry, session, 6, 1, 30d, complete);
            assertTrue(registry.pause(id));
            assertEquals("STALE", registry.cpu(id).memoryStatus());
            assertTrue(registry.resume(id));
            send(registry, session, 7, 3, 80d, absent);
            assertEquals("STALE", registry.cpu(id).memoryStatus());
            assertEquals("FRESH", registry.cpu(id).status());
            send(registry, session, 8, 3, null, complete);
            assertEquals("FRESH", registry.cpu(id).memoryStatus());
            nanos.addAndGet(SECONDS.toNanos(25));
            send(registry, session, 9, 3, 1d, complete);
            nanos.addAndGet(SECONDS.toNanos(5));
            assertEquals("STALE", registry.cpu(id).memoryStatus());
        }
        try (var registry = open()) {
            var next = connect(registry, device);
            assertEquals(List.of("cpu", "memory"), registry.metricCapabilities(next));
            assertEquals("MISSING", registry.cpu(device.deviceId()).memoryStatus());
            var history = registry.history(device.deviceId(), 15);
            assertEquals(9, history.size());
            assertEquals(complete, history.getLast().memory());
            assertEquals(3, history.getLast().epoch());
        }
    }

    private void send(DeviceRegistry registry, DeviceSessions.Session session, long seq, long epoch,
                      Double value, Memory memory) throws Exception {
        var point = new CpuSample(session.deviceId(), session.sessionId().toString(), seq, clock.instant(),
                clock.instant(), value, value == null ? CpuSample.Missing.NO_INTERVAL : null, epoch, memory);
        assertEquals(DeviceAccess.MetricResult.ACCEPTED, registry.metric(session, point, nanos.get()).get().status());
    }

    @Test
    void cpuFreshnessUsesReceiptAndNeverRenewsHeartbeat() throws Exception {
        try (var registry = open()) {
            var device = bind(registry);
            var session = connect(registry, device);
            String id = device.deviceId();
            assertTrue(registry.heartbeat(session).isPresent());
            long receipt = nanos.get();
            var zero = point(session, 2, 0d);
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(1));
            assertEquals(DeviceAccess.MetricResult.ACCEPTED, registry.metric(session, zero, receipt).get().status());
            nanos.set(receipt + TimeUnit.SECONDS.toNanos(15));
            assertEquals("FRESH", registry.cpu(id).status());
            nanos.incrementAndGet();
            registry.metric(session, point(session, 4, null), nanos.get()).get();
            registry.metric(session, point(session, 3, 99d), nanos.get()).get();
            assertEquals("STALE", registry.cpu(id).status());
            assertEquals(zero.receivedAt(), registry.cpu(id).receivedAt());
            assertEquals(0d, registry.cpu(id).percent());
            nanos.set(receipt + TimeUnit.SECONDS.toNanos(30));
            registry.metric(session, point(session, 5, 42d), nanos.get()).get();
            assertEquals(REPORT_TIMEOUT, registry.devices().getFirst().heartbeatStatus());
            assertEquals("STALE", registry.cpu(id).status());
            connect(registry, device);
            assertEquals("MISSING", registry.cpu(id).status());
            assertEquals(4, registry.history(id, 15).size());
        }
    }

    private Path database() {
        return directory.resolve("devices.db");
    }

    private DeviceRegistry open() {
        return DeviceRegistry.open(database(), clock, nanos::get);
    }

    private DeviceAccess.Registration bind(DeviceRegistry registry) {
        return registry.bind(registry.issue("one").code(), "linux", List.of("cpu", "memory")).orElseThrow();
    }

    private DeviceSessions.Session connect(DeviceRegistry registry, DeviceAccess.Registration device) {
        return registry.connect(device.deviceId(), device.credential(), () -> {}).orElseThrow();
    }

    @Test
    void d02QueuedHeartbeatUsesIngressTimeForExpiryDisplayAndFirstCommit() {
        try (var registry = open()) {
            var session = connect(registry, bind(registry));
            var receivedAt = clock.instant();
            long receivedNanos = nanos.get();
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(1));
            assertEquals(ACTIVE, registry.heartbeat(session, receivedAt, receivedNanos).orElseThrow());
            Instant persisted;
            try (var observer = open()) {
                persisted = observer.devices().getFirst().lastHeartbeatAt();
            }
            nanos.set(receivedNanos + TimeUnit.MILLISECONDS.toNanos(29_999));
            assertEquals(ONLINE, registry.devices().getFirst().heartbeatStatus());
            nanos.set(receivedNanos + TimeUnit.SECONDS.toNanos(30));
            var device = registry.devices().getFirst();
            assertAll(
                    () -> assertEquals(receivedAt, persisted),
                    () -> assertEquals(receivedAt, device.lastHeartbeatAt()),
                    () -> assertEquals(REPORT_TIMEOUT, device.heartbeatStatus()));
        }
    }

    @Test
    void d03QueuedHeartbeatsCannotReviveReplacedOrRevokedSessions() {
        try (var registry = open()) {
            var device = bind(registry);
            var old = connect(registry, device);
            var receivedAt = clock.instant();
            long receivedNanos = nanos.get();
            var current = connect(registry, device);
            assertTrue(registry.heartbeat(old, receivedAt, receivedNanos).isEmpty());
            assertNull(registry.devices().getFirst().lastHeartbeatAt());
            nanos.incrementAndGet();
            assertTrue(registry.heartbeat(current, clock.instant(), nanos.get()).isPresent());
            assertTrue(registry.heartbeat(current, receivedAt, receivedNanos).isEmpty());
            assertEquals(clock.instant(), registry.devices().getFirst().lastHeartbeatAt());
            assertTrue(registry.revoke(device.deviceId()));
            assertTrue(registry.heartbeat(current, clock.instant(), nanos.get()).isEmpty());
            assertNull(registry.devices().getFirst().lastHeartbeatAt());
        }
    }

    @Test
    void d02RestartUsesFreshMonotonicWindowAndNeverRevivesOldSession() {
        DeviceAccess.Registration device;
        DeviceSessions.Session old;
        Instant last;
        try (var registry = open()) {
            device = bind(registry);
            old = connect(registry, device);
            assertTrue(registry.heartbeat(old).isPresent());
            nanos.addAndGet(500);
            assertTrue(registry.heartbeat(old).isPresent());
            last = clock.instant();
            registry.disconnect(old);
            connect(registry, bind(registry));
        }
        nanos.addAndGet(TimeUnit.DAYS.toNanos(1));
        try (var registry = open()) {
            registry.markReady();
            var devices = registry.devices();
            assertEquals(last, devices.getFirst().lastHeartbeatAt());
            assertEquals(RECOVERING, devices.getFirst().heartbeatStatus());
            var fresh = connect(registry, device);
            assertTrue(registry.heartbeat(old).isEmpty());
            registry.disconnect(old);
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(30) - 1);
            assertEquals(RECOVERING, registry.devices().getFirst().heartbeatStatus());
            nanos.incrementAndGet();
            assertEquals(REPORT_TIMEOUT, registry.devices().getFirst().heartbeatStatus());
            assertEquals(WAITING_FOR_HEARTBEAT, registry.devices().getLast().heartbeatStatus());
            assertEquals(ACTIVE, registry.heartbeat(fresh).orElseThrow());
            assertEquals(ONLINE, registry.devices().getFirst().heartbeatStatus());
        }
    }

    @Test
    void d02SlowStartupDoesNotConsumeOrExtendRecoveryWindow() {
        try (var registry = open()) {
            assertTrue(registry.heartbeat(connect(registry, bind(registry))).isPresent());
        }
        try (var registry = open()) {
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(45));
            assertEquals(RECOVERING, registry.devices().getFirst().heartbeatStatus());
            registry.markReady();
            nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(29_999));
            assertEquals(RECOVERING, registry.devices().getFirst().heartbeatStatus());
            registry.markReady();
            nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
            assertEquals(REPORT_TIMEOUT, registry.devices().getFirst().heartbeatStatus());
            registry.markReady();
            assertEquals(REPORT_TIMEOUT, registry.devices().getFirst().heartbeatStatus());
        }
    }

    @Test
    void d02ReadinessPreservesEarlyHeartbeatAndLaterConfirmation() {
        DeviceAccess.Registration early;
        DeviceAccess.Registration later;
        DeviceSessions.Session old;
        try (var registry = open()) {
            early = bind(registry);
            later = bind(registry);
            old = connect(registry, early);
            assertTrue(registry.heartbeat(old).isPresent());
            assertTrue(registry.heartbeat(connect(registry, later)).isPresent());
        }
        try (var registry = open()) {
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(40));
            var current = connect(registry, early);
            assertTrue(registry.heartbeat(current).isPresent());
            var receivedAt = clock.instant();
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(1));
            registry.markReady();
            registry.disconnect(old);
            assertTrue(registry.heartbeat(old).isEmpty());
            var devices = registry.devices();
            assertEquals(ONLINE, devices.getFirst().heartbeatStatus());
            assertEquals(receivedAt, devices.getFirst().lastHeartbeatAt());
            assertEquals(RECOVERING, devices.getLast().heartbeatStatus());
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(29));
            assertTrue(registry.heartbeat(connect(registry, later)).isPresent());
            assertEquals(REPORT_TIMEOUT, registry.devices().getFirst().heartbeatStatus());
            assertEquals(ONLINE, registry.devices().getLast().heartbeatStatus());
        }
    }

    @Test
    void d04PausedHeartbeatConfirmsRecoveryAndRevokeErasesEvidence() {
        DeviceAccess.Registration device;
        try (var registry = open()) {
            device = bind(registry);
            assertTrue(registry.pause(device.deviceId()));
            assertEquals(PAUSED, registry.heartbeat(connect(registry, device)).orElseThrow());
        }
        try (var registry = open()) {
            var current = connect(registry, device);
            assertEquals(PAUSED, registry.heartbeat(current).orElseThrow());
            assertTrue(registry.resume(device.deviceId()));
            assertEquals(ONLINE, registry.devices().getFirst().heartbeatStatus());
            var replacement = connect(registry, device);
            assertTrue(registry.heartbeat(current).isEmpty());
            assertEquals(WAITING_FOR_HEARTBEAT, registry.devices().getFirst().heartbeatStatus());
            assertTrue(registry.heartbeat(replacement).isPresent());
            assertTrue(registry.revoke(device.deviceId()));
            assertTrue(registry.heartbeat(replacement).isEmpty());
        }
        try (var registry = open()) {
            var row = registry.devices().getFirst();
            assertEquals(REVOKED, row.state());
            assertNull(row.lastHeartbeatAt());
        }
    }

    @Test
    void d02FirstEvidenceIsDurableAndOrdinaryBeatsDoNotWaitForSqliteWriter() throws Exception {
        try (var registry = open(); var db = DriverManager.getConnection("jdbc:sqlite:" + database());
             var sql = db.createStatement(); var pool = Executors.newFixedThreadPool(2)) {
            var one = connect(registry, bind(registry));
            var two = connect(registry, bind(registry));
            assertTrue(registry.heartbeat(one).isPresent());
            try (var observer = open()) {
                assertEquals(RECOVERING, observer.devices().getFirst().heartbeatStatus());
            }
            nanos.incrementAndGet();
            sql.execute("BEGIN IMMEDIATE");
            try {
                received = new CountDownLatch(1);
                var blocked = pool.submit(() -> assertThrows(IllegalStateException.class, () -> registry.heartbeat(two)));
                assertTrue(received.await(3, TimeUnit.SECONDS));
                var fast = pool.submit(() -> registry.heartbeat(one));
                assertEquals(ACTIVE, fast.get(1, TimeUnit.SECONDS).orElseThrow());
                blocked.get(5, TimeUnit.SECONDS);
                assertNull(registry.devices().getLast().lastHeartbeatAt());
            } finally {
                sql.execute("ROLLBACK");
            }
            assertTrue(registry.heartbeat(two).isPresent());
        }
    }

    @Test
    void d02LegacyDatabasePreservesCredentialsWithoutInventingHeartbeat() throws Exception {
        DeviceAccess.Registration device;
        try (var registry = open()) {
            device = bind(registry);
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + database());
             var sql = db.createStatement()) {
            sql.execute("ALTER TABLE devices DROP COLUMN last_heartbeat");
        }
        try (var registry = open()) {
            var session = connect(registry, device);
            assertEquals(WAITING_FOR_HEARTBEAT, registry.devices().getFirst().heartbeatStatus());
            assertTrue(registry.heartbeat(session).isPresent());
        }
        try (var registry = DeviceRegistry.open(database(), Clock.fixed(start.minusSeconds(100), ZoneOffset.UTC),
                nanos::get)) {
            registry.markReady();
            assertEquals(RECOVERING, registry.devices().getFirst().heartbeatStatus());
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(30));
            assertEquals(REPORT_TIMEOUT, registry.devices().getFirst().heartbeatStatus());
        }
    }

    @Test
    void d02HostTimesFollowOnlyNewerValidReadingsInCurrentSession() throws Exception {
        try (var registry = open()) {
            var device = registry.bind(registry.issue("host").code(), "linux",
                    List.of("cpu", "disk", "network", "tcp")).orElseThrow();
            var id = device.deviceId();
            var session = connect(registry, device);
            registry.heartbeat(session);
            var zero = new HostMetrics.Rate(0d, null);
            var disk = new HostMetrics.Disk(1L, 0L, null);
            var full = new HostMetrics(disk, new HostMetrics.Network(zero, zero), new HostMetrics.Tcp(0L, null));
            var first = clock.instant();
            hostPoint(registry, session, 1, 1, full);
            nanos.addAndGet(SECONDS.toNanos(10));
            var second = clock.instant();
            var partial = new HostMetrics(null,
                    new HostMetrics.Network(new HostMetrics.Rate(null, CpuSample.Missing.NO_INTERVAL), zero),
                    new HostMetrics.Tcp(null, HostMetrics.Missing.UNAVAILABLE));
            hostPoint(registry, session, 3, 1, partial);
            nanos.addAndGet(SECONDS.toNanos(5));
            hostPoint(registry, session, 2, 1, full);
            assertEquals(3, registry.history(id, 15).size());
            var view = registry.cpu(id).host();
            assertEquals(partial, view.latest());
            assertEquals(new DeviceRegistry.Freshness(first, "FRESH"), view.disk());
            assertEquals(view.disk(), view.rx());
            assertEquals(view.disk(), view.tcp());
            assertEquals(new DeviceRegistry.Freshness(second, "FRESH"), view.tx());
            nanos.incrementAndGet();
            var expired = registry.cpu(id).host();
            assertEquals("STALE", expired.rx().status());
            assertEquals("STALE", expired.disk().status());
            assertEquals("STALE", expired.tcp().status());
            assertEquals("FRESH", expired.tx().status());
            assertTrue(registry.pause(id));
            assertEquals("STALE", registry.cpu(id).host().tx().status());
            assertTrue(registry.resume(id));
            hostPoint(registry, session, 4, 3, HostMetrics.NONE);
            assertEquals("STALE", registry.cpu(id).host().tx().status());
            hostPoint(registry, session, 5, 3, full);
            assertEquals("FRESH", registry.cpu(id).host().tx().status());
            nanos.addAndGet(SECONDS.toNanos(15));
            assertEquals("STALE", registry.cpu(id).host().tx().status());
            nanos.addAndGet(SECONDS.toNanos(86400 - 15));
            assertEquals(full, registry.cpu(id).host().latest());
            nanos.incrementAndGet();
            assertEquals(HostMetrics.NONE, registry.cpu(id).host().latest());
            hostPoint(registry, session, 6, 3, full);
            connect(registry, device);
            assertEquals("MISSING", registry.cpu(id).host().disk().status());
            assertNull(registry.cpu(id).host().tcp().at());
        }
    }

    private void hostPoint(DeviceRegistry registry, DeviceSessions.Session session, long seq,
                           long epoch, HostMetrics host) throws Exception {
        var frame = new CpuSample(session.deviceId(), session.sessionId().toString(), seq, clock.instant(),
                clock.instant(), 0d, null, epoch, Memory.NONE, host);
        assertEquals(DeviceAccess.MetricResult.ACCEPTED, registry.metric(session, frame, nanos.get()).get().status());
    }
}
