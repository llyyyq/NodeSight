package io.github.llyyyq.nodesight.center.telemetry;

import io.github.llyyyq.nodesight.center.telemetry.HostMetrics.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static io.github.llyyyq.nodesight.center.telemetry.MetricStore.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class HostMetricsTest {
    @TempDir Path dir;
    private final Instant now = Instant.parse("2026-12-26T00:00:00Z");
    private final List<String> columns = List.of("disk_total", "disk_available", "disk_missing",
            "net_rx", "net_tx", "net_rx_missing", "net_tx_missing", "tcp_established", "tcp_missing");

    private Path db() { return dir.resolve("history.db"); }

    private CpuHistory open(Instant at) throws SQLException {
        return new CpuHistory(db(), Clock.fixed(at, ZoneOffset.UTC), p -> true);
    }

    @Test
    void d06MigratesCpuAndMemoryWithoutInventingHostReadings() throws Exception {
        var cpu = new CpuSample("d", "s", 1, now, now, 0d, null);
        var memory = new CpuSample("d", "s", 2, now, now, 1d, null, 3, new Memory(8L, 0L, null));
        try (var history = open(now)) {
            assertEquals(STORED, history.append(cpu));
            assertEquals(STORED, history.append(memory));
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + db()); var sql = db.createStatement()) {
            for (var column : columns) {
                if (sql.executeQuery("SELECT 1 FROM pragma_table_info('cpu_point') WHERE name='" + column + "'").next()) {
                    sql.execute("ALTER TABLE cpu_point DROP COLUMN " + column);
                }
            }
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            try (var history = open(now); var db = DriverManager.getConnection("jdbc:sqlite:" + db());
                 var sql = db.createStatement()) {
                assertEquals(List.of(cpu, memory), history.history("d", now, now));
                assertEquals(DUPLICATE, history.append(memory));
                var names = new java.util.HashSet<String>();
                try (var rows = sql.executeQuery("PRAGMA table_info(cpu_point)")) {
                    while (rows.next()) names.add(rows.getString("name"));
                }
                assertEquals(9, columns.stream().filter(names::contains).count());
                try (var rows = sql.executeQuery("SELECT " + String.join(",", columns) + " FROM cpu_point")) {
                    while (rows.next()) {
                        for (var column : columns) assertNull(rows.getObject(column));
                    }
                }
            }
        }
    }

    @Test
    void d06LateIndexFailureRollsBackMigrationAndAllowsRetry() throws Exception {
        var past = now.minusSeconds(86401);
        var expired = new CpuSample("d", "s", 1, past, past, 5d, null);
        var cpu = new CpuSample("d", "s", 2, now, now, 0d, null);
        var memory = new CpuSample("d", "s", 3, now, now, 1d, null, 5, new Memory(8L, 0L, null));
        try (var history = open(past)) {
            assertEquals(STORED, history.append(expired));
        }
        try (var history = open(now)) {
            assertEquals(1, history.cleanup(1));
            assertEquals(REPLAY, history.append(expired));
            assertEquals(STORED, history.append(cpu));
            assertEquals(STORED, history.append(memory));
            assertEquals(CONFLICT, history.append(new CpuSample("d", "s", 2, now, now, 9d, null)));
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + db()); var sql = db.createStatement()) {
            for (var column : columns) {
                sql.execute("ALTER TABLE cpu_point DROP COLUMN " + column);
            }
            // 初始化依次加列、创建 cpu_history、创建 cpu_expiry。只阻断最后一个索引。
            sql.execute("DROP INDEX cpu_history");
            sql.execute("DROP INDEX cpu_expiry");
            sql.execute("CREATE TABLE cpu_expiry(blocker INTEGER)");
        }

        var failure = assertThrows(SQLException.class, () -> {
            try (var ignored = open(now)) {
                fail("Expected cpu_expiry index creation to fail");
            }
        });
        assertTrue(failure.getMessage().contains("cpu_expiry"), failure::getMessage);
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + db()); var sql = db.createStatement()) {
            try (var rows = sql.executeQuery("PRAGMA table_info(cpu_point)")) {
                while (rows.next()) {
                    assertFalse(columns.contains(rows.getString("name")));
                }
            }
            try (var rows = sql.executeQuery("SELECT 1 FROM sqlite_schema WHERE name='cpu_history'")) {
                assertFalse(rows.next());
            }
            try (var rows = sql.executeQuery("SELECT cleared,conflicts,replays FROM cpu_session")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getLong("cleared"));
                assertEquals(1, rows.getLong("conflicts"));
                assertEquals(1, rows.getLong("replays"));
                assertFalse(rows.next());
            }
            sql.execute("DROP TABLE cpu_expiry");
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            try (var history = open(now)) {
                assertEquals(List.of(cpu, memory), history.history("d", now, now));
                assertEquals(DUPLICATE, history.append(cpu));
                assertEquals(DUPLICATE, history.append(memory));
                assertEquals(REPLAY, history.append(expired));
                assertEquals(2 + attempt, history.replays("d", "s"));
                assertEquals(1, history.conflicts("d", "s"));
            }
        }
    }

    private CpuSample frame(long seq, HostMetrics host) {
        return new CpuSample("d", "s", seq, now, now, 0d, null, 3, Memory.NONE, host);
    }

    @Test
    void d01RejectsIncompleteGroupsAndInvalidNumbers() {
        assertThrows(IllegalArgumentException.class, () -> new Disk(0L, 0L, null));
        assertThrows(IllegalArgumentException.class, () -> new Disk(1L, -1L, null));
        assertThrows(IllegalArgumentException.class, () -> new Disk(1L, 2L, null));
        assertThrows(IllegalArgumentException.class, () -> new Disk(1L, null, null));
        assertThrows(IllegalArgumentException.class, () -> new Disk(null, 0L, Missing.UNAVAILABLE));
        assertThrows(IllegalArgumentException.class, () -> new Disk(1L, 0L, Missing.PERMISSION_DENIED));
        assertThrows(IllegalArgumentException.class, () -> new Tcp(-1L, null));
        assertThrows(IllegalArgumentException.class, () -> new Tcp(0L, Missing.UNAVAILABLE));
        assertThrows(IllegalArgumentException.class, () -> new Tcp(null, null));
        assertThrows(IllegalArgumentException.class, () -> new Rate(null, null));
        assertThrows(IllegalArgumentException.class, () -> new Rate(0d, CpuSample.Missing.NO_INTERVAL));
        for (double invalid : new double[]{-1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> new Rate(invalid, null));
        }
        var zero = new Rate(-0d, null);
        assertEquals(new Rate(0d, null), zero);
        assertThrows(NullPointerException.class, () -> new Network(zero, null));
        assertThrows(NullPointerException.class, () -> new Network(null, zero));
    }

    @Test
    void d03SingleDirectionResetAndOneFieldConflictsSurviveRestart() throws Exception {
        var disk = new Disk(Long.MAX_VALUE, 0L, null);
        var tcp = new Tcp(0L, null);
        var reset = new Rate(null, CpuSample.Missing.NO_INTERVAL);
        var tx = new Rate(12.25, null);
        var net = new Network(reset, tx);
        var first = frame(2, new HostMetrics(disk, net, tcp));
        var missing = frame(1, new HostMetrics(new Disk(null, null, Missing.PERMISSION_DENIED),
                new Network(new Rate(null, CpuSample.Missing.UNAVAILABLE), new Rate(null, CpuSample.Missing.PERMISSION_DENIED)),
                new Tcp(null, Missing.UNAVAILABLE)));
        try (var history = open(now)) {
            assertEquals(STORED, history.append(first));
            assertEquals(STORED, history.append(missing));
            assertEquals(first, history.latest("d", "s").orElseThrow());
        }
        try (var history = open(now)) {
            assertEquals(DUPLICATE, history.append(first));
            var changes = List.of(new HostMetrics(disk, new Network(reset, new Rate(12.5, null)), tcp),
                    new HostMetrics(disk, new Network(new Rate(null, CpuSample.Missing.UNAVAILABLE), tx), tcp),
                    new HostMetrics(new Disk(Long.MAX_VALUE, 1L, null), net, tcp),
                    new HostMetrics(disk, net, new Tcp(1L, null)), HostMetrics.NONE);
            for (var change : changes) {
                assertEquals(CONFLICT, history.append(frame(2, change)));
            }
            assertEquals(changes.size(), history.conflicts("d", "s"));
            assertEquals(List.of(first, missing), history.history("d", now, now));
        }
    }

    @Test
    void d06RollbackRetryAndCleanupKeepOneWatermark() throws Exception {
        var point = frame(7, new HostMetrics(new Disk(1L, 1L, null),
                new Network(new Rate(-0d, null), new Rate(Double.MAX_VALUE, null)), new Tcp(Long.MAX_VALUE, null)));
        try (var history = open(now); var db = DriverManager.getConnection("jdbc:sqlite:" + db());
             var sql = db.createStatement()) {
            sql.execute("""
                    CREATE TRIGGER fail_host AFTER INSERT ON cpu_point WHEN NEW.net_rx=0
                    BEGIN SELECT RAISE(ABORT,'rollback'); END
                    """);
            assertThrows(SQLException.class, () -> history.append(point));
            assertTrue(history.history("d", now, now).isEmpty());
            sql.execute("DROP TRIGGER fail_host");
            assertEquals(STORED, history.append(point));
        }
        var edge = now.plusSeconds(86400);
        try (var history = open(edge)) {
            assertEquals(List.of(point), history.history("d", now, edge));
            assertEquals(0, history.cleanup(1));
        }
        try (var history = open(edge.plusNanos(1))) {
            assertTrue(history.history("d", now, edge).isEmpty());
            assertEquals(1, history.cleanup(1));
        }
        try (var history = open(edge.plusSeconds(1))) {
            assertEquals(REPLAY, history.append(point));
            assertEquals(1, history.replays("d", "s"));
        }
    }
}
