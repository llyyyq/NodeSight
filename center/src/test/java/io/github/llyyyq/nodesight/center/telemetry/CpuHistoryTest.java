package io.github.llyyyq.nodesight.center.telemetry;

import java.nio.file.Path;
import java.sql.*;
import java.time.*;
import java.util.List;
import java.util.concurrent.Executors;

import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.github.llyyyq.nodesight.center.telemetry.MetricStore.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class CpuHistoryTest {
    @TempDir Path dir;
    private final Instant now = Instant.parse("2026-12-26T00:00:00.123456789Z");

    @Test
    void d06PruneOnlyRetiredSessionsWithNoRemainingHistory() throws Exception {
        try (var h = open(now)) {
            h.append(sample(4, now, 42));
            assertEquals(0, h.pruneSessions((device, session) -> false));
        }
        try (var h = open(now.plusSeconds(86401))) {
            assertEquals(1, h.cleanup(1));
            assertEquals(0, h.pruneSessions((device, session) -> true));
            assertEquals(REPLAY, h.append(sample(3, now.plusSeconds(86401), 1)));
            assertEquals(1, h.pruneSessions((device, session) -> false));
        }
    }

    private Path db() { return dir.resolve("nodesight.db"); }

    private CpuHistory open(Instant time) throws SQLException {
        return new CpuHistory(db(), Clock.fixed(time, ZoneOffset.UTC), point -> true);
    }

    private CpuSample sample(long seq, Instant receipt, double value) {
        return new CpuSample("d", "s", seq, now.minusSeconds(100 - seq), receipt, value, null);
    }

    @Test
    void d06MigratesLegacyPointsWithoutChangingDeduplicationKey() throws Exception {
        var original = sample(1, now, 42);
        try (var history = open(now)) {
            assertEquals(STORED, history.append(original));
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + db()); var sql = db.createStatement()) {
            sql.execute("ALTER TABLE cpu_point DROP COLUMN epoch");
            sql.execute("ALTER TABLE cpu_point DROP COLUMN memory_total");
            sql.execute("ALTER TABLE cpu_point DROP COLUMN memory_available");
            sql.execute("ALTER TABLE cpu_point DROP COLUMN memory_missing");
        }
        try (var history = open(now)) {
            assertEquals(original, history.latest("d", "s").orElseThrow());
            assertEquals(DUPLICATE, history.append(original));
            var differentEpoch = new CpuSample("d", "s", 1, original.sampledAt(), now, 42d, null, 3);
            assertEquals(CONFLICT, history.append(differentEpoch));
        }
        try (var history = open(now)) {
            assertEquals(original, history.latest("d", "s").orElseThrow());
        }
    }

    @Test
    void d06MemoryMigrationKeepsCpuEpochAndCounters() throws Exception {
        var old = new CpuSample("d", "s", 3, now, now, 0d, null, 5);
        try (var history = open(now)) {
            assertEquals(STORED, history.append(old));
            assertEquals(CONFLICT, history.append(sample(3, now, 4)));
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + db()); var sql = db.createStatement()) {
            sql.execute("ALTER TABLE cpu_point DROP COLUMN memory_total");
            sql.execute("ALTER TABLE cpu_point DROP COLUMN memory_available");
            sql.execute("ALTER TABLE cpu_point DROP COLUMN memory_missing");
        }
        try (var history = open(now)) {
            assertEquals(List.of(old), history.history("d", Instant.EPOCH, now));
            assertEquals(1, history.conflicts("d", "s"));
            assertEquals(DUPLICATE, history.append(old));
            var added = new CpuSample("d", "s", 3, now, now, 0d, null, 5, new Memory(8L, 4L, null));
            assertEquals(CONFLICT, history.append(added));
            assertEquals(2, history.conflicts("d", "s"));
        }
    }

    @Test
    void d06JointInsertRollsBackAndCleanupPreservesWatermarkAcrossRestart() throws Exception {
        var frame = new CpuSample("d", "s", 12, now, now, 0d, null, 3, new Memory(8L, 0L, null));
        try (var history = open(now); var db = DriverManager.getConnection("jdbc:sqlite:" + db());
             var sql = db.createStatement()) {
            sql.execute("""
                    CREATE TRIGGER fail_frame AFTER INSERT ON cpu_point WHEN NEW.memory_available=0
                    BEGIN SELECT RAISE(ABORT,'rollback'); END
                    """);
            assertThrows(SQLException.class, () -> history.append(frame));
            assertTrue(history.history("d", Instant.EPOCH, now).isEmpty());
            sql.execute("DROP TRIGGER fail_frame");
            assertEquals(STORED, history.append(frame));
        }
        var edge = now.plusSeconds(86400);
        try (var history = open(edge)) {
            assertEquals(List.of(frame), history.history("d", Instant.EPOCH, edge));
        }
        try (var history = open(edge.plusNanos(1))) {
            assertTrue(history.history("d", Instant.EPOCH, edge.plusNanos(1)).isEmpty());
            assertEquals(1, history.cleanup(1));
        }
        try (var history = open(edge.plusSeconds(1))) {
            assertEquals(REPLAY, history.append(frame));
            assertEquals(1, history.replays("d", "s"));
        }
    }

    @Test
    void d01RejectsInvalidSamples() {
        for (double n : new double[]{-1, 101, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> sample(1, now, n));
        }
        assertThrows(IllegalArgumentException.class, () -> sample(0, now, 0));
        assertThrows(IllegalArgumentException.class, () -> new CpuSample("d", "s", 1, now, now, null, null));
        assertThrows(IllegalArgumentException.class, () -> new CpuSample("d", "s", 1, now, now, 0d,
                CpuSample.Missing.NO_INTERVAL));
    }

    @Test
    void d03DuplicateConflictAndLatePointKeepFirstFact() throws Exception {
        try (var h = open(now)) {
            var first = sample(3, now.minusSeconds(1), 0);
            assertEquals(STORED, h.append(first));
            assertEquals(DUPLICATE, h.append(sample(3, now, 0)));
            assertEquals(CONFLICT, h.append(sample(3, now, 1)));
            assertEquals(STORED, h.append(sample(1, now, 100)));
            assertEquals(first, h.latest("d", "s").orElseThrow());
            assertEquals(2, h.history("d", now.minusSeconds(1), now).size());
            assertEquals(1, h.conflicts("d", "s"));
        }
    }

    @Test
    void d05ReopensAlongsideRegistryWithMissingAndZero() throws Exception {
        var gap = new CpuSample("d", "s", 2, now, now, null, CpuSample.Missing.PERMISSION_DENIED);
        try (var registry = DeviceRegistry.open(db()); var h = open(now)) {
            var ticket = registry.issue("test");
            h.append(sample(1, now, 0));
            h.append(gap);
            assertTrue(registry.cancel(ticket.id()));
        }
        try (var h = open(now)) {
            assertEquals(List.of(sample(1, now, 0), gap), h.history("d", now, now));
            assertEquals(gap, h.latest("d", "s").orElseThrow());
            assertTrue(h.latest("d", "another").isEmpty());
        }
    }

    @Test
    void d06CleanupChecksExistingKeysBeforeWatermark() throws Exception {
        var cutoff = now.minusSeconds(86400);
        try (var h = open(cutoff)) {
            h.append(sample(5, cutoff.minusNanos(2), 1));
            h.append(sample(6, cutoff.minusNanos(1), 2));
            h.append(sample(2, cutoff, 3));
        }
        try (var h = open(now)) {
            assertEquals(List.of(sample(2, cutoff, 3)), h.history("d", Instant.EPOCH, now));
            assertTrue(h.latest("d", "s").isEmpty());
            assertEquals(1, h.cleanup(1));
            assertEquals(1, h.cleanup(1));
            assertEquals(0, h.cleanup(1));
        }
        try (var h = open(now)) {
            assertEquals(REPLAY, h.append(sample(5, now, 1)));
            assertEquals(REPLAY, h.append(sample(4, now, 1)));
            assertEquals(2, h.replays("d", "s"));
            assertEquals(DUPLICATE, h.append(sample(2, now, 3)));
            assertEquals(CONFLICT, h.append(sample(2, now, 4)));
            assertEquals(EXPIRED, h.append(sample(7, cutoff.minusNanos(1), 1)));
            assertEquals(STORED, h.append(sample(7, now, 1)));
        }
    }

    @Test
    void d03DeniedSessionLeavesNoFacts() throws Exception {
        try (var h = new CpuHistory(db(), Clock.fixed(now, ZoneOffset.UTC), point -> false)) {
            assertEquals(DENIED, h.append(sample(1, now, 1)));
            assertTrue(h.history("d", Instant.EPOCH, now).isEmpty());
        }
    }

    @Test
    void d06ConcurrentWritersCommitOnlyOnce() throws Exception {
        try (var a = open(now); var b = open(now); var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> a.append(sample(1, now, 0)));
            var two = pool.submit(() -> b.append(sample(1, now, 0)));
            assertTrue(List.of(one.get(), two.get()).containsAll(List.of(STORED, DUPLICATE)));
        }
    }

    @Test
    void d05FailedWriteRollsBackAndCanRetry() throws Exception {
        try (var h = open(now); var db = DriverManager.getConnection("jdbc:sqlite:" + db());
             var sql = db.createStatement()) {
            sql.execute("""
                    CREATE TRIGGER fail_cpu BEFORE INSERT ON cpu_point
                    BEGIN SELECT RAISE(ABORT,'write failed'); END
                    """);
            assertThrows(SQLException.class, () -> h.append(sample(1, now, 0)));
            assertTrue(h.history("d", Instant.EPOCH, now).isEmpty());
            sql.execute("DROP TRIGGER fail_cpu");
            assertEquals(STORED, h.append(sample(1, now, 0)));
        }
    }

    @Test
    void d02MissingAndLatePointsCannotRefreshLastValidValue() throws Exception {
        try (var h = open(now)) {
            var valid = sample(3, now.minusSeconds(15), 0);
            h.append(valid);
            h.append(new CpuSample("d", "s", 4, now, now, null, CpuSample.Missing.NO_INTERVAL));
            h.append(sample(2, now, 100));
            assertEquals(valid, h.latestValid("d", "s").orElseThrow());
            assertFalse(valid.staleAt(now));
            assertTrue(valid.staleAt(now.plusNanos(1)));
        }
    }

    @Test
    void d06DuplicateFloodDoesNotChangeOtherDevicesOrSessions() throws Exception {
        try (var h = open(now)) {
            var point = sample(1, now, 1);
            var other = new CpuSample("b", "s", 1, now, now, 2d, null);
            var replacement = new CpuSample("d", "t", 1, now, now, 3d, null);
            h.append(point);
            for (int i = 0; i < 120; i++) {
                assertEquals(DUPLICATE, h.append(point));
                if (i == 60) {
                    assertEquals(STORED, h.append(other));
                    assertEquals(STORED, h.append(replacement));
                }
            }
            assertEquals(List.of(other), h.history("b", now, now));
            assertEquals(replacement, h.latest("d", "t").orElseThrow());
            assertEquals(point, h.latest("d", "s").orElseThrow());
        }
    }

    @Test
    void d06StillStoredExpiredKeyIsClassifiedBeforeCleanup() throws Exception {
        var point = sample(1, now, 1);
        try (var h = open(now)) {
            h.append(point);
        }
        try (var h = open(now.plusSeconds(86401))) {
            assertEquals(DUPLICATE, h.append(point));
            assertTrue(h.history("d", now, now).isEmpty());
            assertEquals(1, h.cleanup(32));
            assertEquals(REPLAY, h.append(point));
        }
    }
}
