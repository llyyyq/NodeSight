package io.github.llyyyq.nodesight.center.telemetry;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;
import java.util.concurrent.locks.Lock;

public final class CpuHistory implements MetricStore {
    private final Connection writer;
    private final Connection reader;
    private final Clock clock;
    private final Predicate<CpuSample> allowed;

    /** allowed 在取得写锁后复核，必须无阻塞且不反向获取注册表锁。 */
    public CpuHistory(Path database, Clock clock, Predicate<CpuSample> allowed) throws SQLException {
        this.clock = Objects.requireNonNull(clock);
        this.allowed = Objects.requireNonNull(allowed);
        String url = "jdbc:sqlite:" + database.toAbsolutePath();
        var options = new Properties();
        options.setProperty("busy_timeout", "1500");
        writer = DriverManager.getConnection(url, options);
        try {
            initialize();
            reader = DriverManager.getConnection(url, options);
        } catch (SQLException | RuntimeException failure) {
            try {
                writer.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private void initialize() throws SQLException {
        try (var sql = writer.createStatement()) {
            try (var row = sql.executeQuery("SELECT sqlite_version()")) {
                row.next();
                int[] version = Arrays.stream(row.getString(1).split("[.]")).mapToInt(Integer::parseInt).toArray();
                if (Arrays.compare(version, new int[]{3, 51, 3}) < 0) {
                    throw new SQLException("SQLite 3.51.3 or newer required");
                }
            }
            try (var mode = sql.executeQuery("PRAGMA journal_mode=WAL")) {
                if (!mode.next() || !"wal".equalsIgnoreCase(mode.getString(1))) {
                    throw new SQLException("WAL unavailable");
                }
            }
            sql.execute("PRAGMA synchronous=FULL");
        }
        writer.setAutoCommit(false);
        try (var sql = writer.createStatement()) {
            sql.execute("CREATE TABLE IF NOT EXISTS cpu_device(d INTEGER PRIMARY KEY, device TEXT UNIQUE NOT NULL)");
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS cpu_session(
                        s INTEGER PRIMARY KEY, d INTEGER NOT NULL, session TEXT NOT NULL,
                        cleared INTEGER NOT NULL DEFAULT 0, conflicts INTEGER NOT NULL DEFAULT 0,
                        replays INTEGER NOT NULL DEFAULT 0, UNIQUE(d,session))
                    """);
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS cpu_point(
                        d INTEGER NOT NULL, s INTEGER NOT NULL, seq INTEGER NOT NULL,
                        sampled TEXT NOT NULL, seconds INTEGER NOT NULL, nanos INTEGER NOT NULL,
                        value REAL, missing TEXT, CHECK ((value IS NULL) != (missing IS NULL)),
                        UNIQUE(d,s,seq))
                    """);
            // 旧版样本没有授权编号，按原会话的初始代次保留，不改变唯一键。
            if (number(writer, "SELECT count(*) FROM pragma_table_info('cpu_point') WHERE name='epoch'") == 0) {
                sql.execute("ALTER TABLE cpu_point ADD COLUMN epoch INTEGER NOT NULL DEFAULT 1 CHECK(epoch>0)");
            }
            for (var column : List.of("memory_total INTEGER", "memory_available INTEGER", "memory_missing TEXT",
                    "disk_total INTEGER", "disk_available INTEGER", "disk_missing TEXT",
                    "net_rx REAL", "net_tx REAL", "net_rx_missing TEXT", "net_tx_missing TEXT",
                    "tcp_established INTEGER", "tcp_missing TEXT")) {
                String name = column.substring(0, column.indexOf(' '));
                if (number(writer, "SELECT count(*) FROM pragma_table_info('cpu_point') WHERE name=?", name) == 0) {
                    sql.execute("ALTER TABLE cpu_point ADD COLUMN " + column);
                }
            }
            sql.execute("CREATE INDEX IF NOT EXISTS cpu_history ON cpu_point(d,seconds,nanos)");
            sql.execute("CREATE INDEX IF NOT EXISTS cpu_expiry ON cpu_point(seconds,nanos)");
            sql.execute("""
                    CREATE TRIGGER IF NOT EXISTS cpu_watermark AFTER DELETE ON cpu_point
                    BEGIN
                        UPDATE cpu_session SET cleared=max(cleared,OLD.seq) WHERE s=OLD.s;
                    END
                    """);
            writer.commit();
        } catch (SQLException failure) {
            writer.rollback();
            throw failure;
        }
        writer.setAutoCommit(true);
    }

    /** 单点立即提交。只有 COMMIT 成功后调用方才能得到结果。 */
    public synchronized Result append(CpuSample point) throws SQLException {
        return append(point, null, () -> true, () -> {});
    }

    /** published 只发布内存快照，不可阻塞或执行网络回调。 */
    public synchronized Result append(CpuSample point, Lock commitLock, BooleanSupplier current,
                                      Runnable published) throws SQLException {
        Objects.requireNonNull(point);
        try (var tx = writer.createStatement()) {
            tx.execute("BEGIN IMMEDIATE");
            try {
                if (!current.getAsBoolean() || !allowed.test(point)) {
                    tx.execute("ROLLBACK");
                    return Result.DENIED;
                }
                Result result = insert(point);
                // 持有 SQLite 写锁时绝不等待权限变更。终检与提交不可拆开。
                if (commitLock != null && !commitLock.tryLock()) {
                    tx.execute("ROLLBACK");
                    return Result.DENIED;
                }
                try {
                    if (!current.getAsBoolean()) {
                        tx.execute("ROLLBACK");
                        return Result.DENIED;
                    }
                    tx.execute(result == Result.EXPIRED ? "ROLLBACK" : "COMMIT");
                    if (result == Result.STORED) {
                        published.run();
                    }
                    return result;
                } finally {
                    if (commitLock != null) {
                        commitLock.unlock();
                    }
                }
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    tx.execute("ROLLBACK");
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        }
    }

    private Result insert(CpuSample point) throws SQLException {
        var received = point.receivedAt();
        update("INSERT INTO cpu_device(device) VALUES(?) ON CONFLICT DO NOTHING", point.deviceId());
        long d = number(writer, "SELECT d FROM cpu_device WHERE device=?", point.deviceId());
        update("INSERT INTO cpu_session(d,session) VALUES(?,?) ON CONFLICT DO NOTHING", d, point.sessionId());
        long s = number(writer, "SELECT s FROM cpu_session WHERE d=? AND session=?", d, point.sessionId());
        try (var sql = writer.prepareStatement("SELECT * FROM cpu_point WHERE d=? AND s=? AND seq=?")) {
            bind(sql, d, s, point.sequence());
            try (var row = sql.executeQuery()) {
                if (row.next()) {
                    if (point.samePayload(read(row, point.deviceId(), point.sessionId()))) {
                        return Result.DUPLICATE;
                    }
                    update("UPDATE cpu_session SET conflicts=conflicts+1 WHERE s=?", s);
                    return Result.CONFLICT;
                }
            }
        }
        if (point.sequence() <= number(writer, "SELECT cleared FROM cpu_session WHERE s=?", s)) {
            update("UPDATE cpu_session SET replays=replays+1 WHERE s=?", s);
            return Result.REPLAY;
        }
        if (received.isBefore(cutoff())) {
            return Result.EXPIRED;
        }
        var memory = point.memory();
        var disk = point.host().disk();
        var net = point.host().network();
        var tcp = point.host().tcp();
        if (update("""
                INSERT INTO cpu_point(d,s,seq,sampled,seconds,nanos,value,missing,epoch,
                    memory_total,memory_available,memory_missing,disk_total,disk_available,disk_missing,
                    net_rx,net_tx,net_rx_missing,net_tx_missing,tcp_established,tcp_missing)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                d, s, point.sequence(), point.sampledAt().toString(), received.getEpochSecond(), received.getNano(),
                point.cpuPercent(), point.missing() == null ? null : point.missing().name(), point.epoch(),
                memory.totalBytes(), memory.availableBytes(),
                name(memory.missing()), disk == null ? null : disk.totalBytes(), disk == null ? null : disk.availableBytes(),
                disk == null ? null : name(disk.missing()), net == null ? null : net.rx().bytesPerSec(),
                net == null ? null : net.tx().bytesPerSec(), net == null ? null : name(net.rx().missing()),
                net == null ? null : name(net.tx().missing()), tcp == null ? null : tcp.established(),
                tcp == null ? null : name(tcp.missing())) != 1) {
            throw new SQLException("CPU point not inserted");
        }
        return Result.STORED;
    }

    /** 接收时间闭区间，恰好 24 小时仍可见。 */
    public List<CpuSample> history(String device, Instant from, Instant to) throws SQLException {
        synchronized (reader) {
            Instant cutoff = cutoff();
            Instant lower = from.isBefore(cutoff) ? cutoff : from;
            try (var sql = reader.prepareStatement("""
                    SELECT p.*, session FROM cpu_device JOIN cpu_point p USING(d) JOIN cpu_session USING(d,s)
                    WHERE device=? AND (seconds,nanos)>=(?,?) AND (seconds,nanos)<=(?,?)
                    ORDER BY seconds,nanos,p.rowid
                    """)) {
                bind(sql, device, lower.getEpochSecond(), lower.getNano(), to.getEpochSecond(), to.getNano());
                var points = new ArrayList<CpuSample>();
                try (var rows = sql.executeQuery()) {
                    while (rows.next()) {
                        points.add(read(rows, device, rows.getString("session")));
                    }
                }
                return List.copyOf(points);
            }
        }
    }

    /** 只在指定会话内取最高序号。该点过期或已清理时，不回退到迟到的低序号。 */
    public Optional<CpuSample> latest(String device, String session) throws SQLException {
        return latest(device, session, false);
    }

    public Optional<CpuSample> latestValid(String device, String session) throws SQLException {
        return latest(device, session, true);
    }

    private Optional<CpuSample> latest(String device, String session, boolean validOnly) throws SQLException {
        synchronized (reader) {
            try (var sql = reader.prepareStatement("""
                    SELECT p.* FROM cpu_device JOIN cpu_session USING(d) JOIN cpu_point p USING(d,s)
                    WHERE device=? AND session=? AND seq>cleared AND (?=0 OR value IS NOT NULL)
                    ORDER BY seq DESC LIMIT 1
                    """)) {
                bind(sql, device, session, validOnly ? 1 : 0);
                try (var row = sql.executeQuery()) {
                    if (!row.next()) {
                        return Optional.empty();
                    }
                    var point = read(row, device, session);
                    return point.receivedAt().isBefore(cutoff()) ? Optional.empty() : Optional.of(point);
                }
            }
        }
    }

    public long conflicts(String device, String session) throws SQLException {
        return number(reader, "SELECT conflicts FROM cpu_session JOIN cpu_device USING(d) WHERE device=? AND session=?",
                device, session);
    }

    public long replays(String device, String session) throws SQLException {
        return number(reader, "SELECT replays FROM cpu_session JOIN cpu_device USING(d) WHERE device=? AND session=?",
                device, session);
    }

    private long pruneCursor;

    /** 由单写线程在事务间调用。活动或仍有在途点的会话必须保留清理水位。 */
    public synchronized int pruneSessions(java.util.function.BiPredicate<String, String> active) throws SQLException {
        var retired = new ArrayList<Long>();
        int scanned = 0;
        synchronized (reader) {
            try (var sql = reader.prepareStatement("""
                    SELECT s, device, session FROM cpu_session JOIN cpu_device USING(d)
                    WHERE s>? ORDER BY s LIMIT 32
                    """)) {
                sql.setLong(1, pruneCursor);
                try (var rows = sql.executeQuery()) {
                    while (rows.next()) {
                        scanned++;
                        pruneCursor = rows.getLong(1);
                        if (!active.test(rows.getString(2), rows.getString(3))) {
                            retired.add(pruneCursor);
                        }
                    }
                }
            }
        }
        if (scanned < 32) {
            pruneCursor = 0;
        }
        if (retired.isEmpty()) {
            return 0;
        }
        var params = String.join(",", java.util.Collections.nCopies(retired.size(), "?"));
        return update("DELETE FROM cpu_session WHERE s IN (" + params + ") AND NOT EXISTS "
                + "(SELECT 1 FROM cpu_point p WHERE p.d=cpu_session.d AND p.s=cpu_session.s)", retired.toArray());
    }

    public synchronized int cleanup(int limit) throws SQLException {
        if (limit < 1 || limit > 32) {
            throw new IllegalArgumentException("Cleanup limit must be 1..32");
        }
        Instant cutoff = cutoff();
        return update("""
                DELETE FROM cpu_point WHERE rowid IN (
                    SELECT rowid FROM cpu_point WHERE (seconds,nanos)<(?,?) ORDER BY seconds,nanos LIMIT ?)
                """, cutoff.getEpochSecond(), cutoff.getNano(), limit);
    }

    private Instant cutoff() {
        return clock.instant().minus(Duration.ofHours(24));
    }

    private static CpuSample read(ResultSet row, String device, String session) throws SQLException {
        String reason = row.getString("missing");
        String missing = row.getString("memory_missing");
        var memory = new Memory(nullableLong(row, "memory_total"), nullableLong(row, "memory_available"),
                missing == null ? null : Memory.Missing.valueOf(missing));
        return new CpuSample(device, session, row.getLong("seq"), Instant.parse(row.getString("sampled")),
                Instant.ofEpochSecond(row.getLong("seconds"), row.getInt("nanos")),
                reason == null ? row.getDouble("value") : null,
                reason == null ? null : CpuSample.Missing.valueOf(reason), row.getLong("epoch"), memory, readHost(row));
    }

    private static String name(Enum<?> reason) {
        return reason == null ? null : reason.name();
    }

    private static HostMetrics readHost(ResultSet row) throws SQLException {
        Long total = nullableLong(row, "disk_total");
        Long available = nullableLong(row, "disk_available");
        String diskReason = row.getString("disk_missing");
        var disk = total == null && available == null && diskReason == null ? null
                : new HostMetrics.Disk(total, available, diskReason == null ? null : HostMetrics.Missing.valueOf(diskReason));
        var rx = readRate(row, "net_rx");
        var tx = readRate(row, "net_tx");
        var network = rx == null && tx == null ? null : new HostMetrics.Network(rx, tx);
        Long count = nullableLong(row, "tcp_established");
        String tcpReason = row.getString("tcp_missing");
        var tcp = count == null && tcpReason == null ? null
                : new HostMetrics.Tcp(count, tcpReason == null ? null : HostMetrics.Missing.valueOf(tcpReason));
        return new HostMetrics(disk, network, tcp);
    }

    private static HostMetrics.Rate readRate(ResultSet row, String column) throws SQLException {
        double value = row.getDouble(column);
        Double rate = row.wasNull() ? null : value;
        String reason = row.getString(column + "_missing");
        return rate == null && reason == null ? null
                : new HostMetrics.Rate(rate, reason == null ? null : CpuSample.Missing.valueOf(reason));
    }

    private static Long nullableLong(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private static void bind(PreparedStatement sql, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            sql.setObject(i + 1, values[i]);
        }
    }

    private int update(String statement, Object... values) throws SQLException {
        try (var sql = writer.prepareStatement(statement)) {
            bind(sql, values);
            return sql.executeUpdate();
        }
    }

    private static long number(Connection db, String statement, Object... values) throws SQLException {
        synchronized (db) {
            try (var sql = db.prepareStatement(statement)) {
                bind(sql, values);
                try (var row = sql.executeQuery()) {
                    return row.next() ? row.getLong(1) : 0;
                }
            }
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        synchronized (reader) {
            try (reader; writer) {
                // 两个连接都要释放。
            }
        }
    }
}
