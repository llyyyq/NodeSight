package io.github.llyyyq.nodesight.center.device;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import io.github.llyyyq.nodesight.center.device.DeviceAccess.State;

/** 连接由单中心的 DeviceRegistry 串行使用。 */
final class DeviceStore implements AutoCloseable {
    private final Connection writer;
    private final Connection reader;

    DeviceStore(Path database) {
        String url = "jdbc:sqlite:" + database.toAbsolutePath();
        try {
            writer = DriverManager.getConnection(url);
            try {
                initialize();
                reader = DriverManager.getConnection(url);
            } catch (SQLException | RuntimeException failure) {
                try {
                    writer.close();
                } catch (SQLException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                throw failure;
            }
        } catch (SQLException failure) {
            throw storageError(failure);
        }
    }

    private void initialize() throws SQLException {
        try (var sql = writer.createStatement()) {
            try (var result = sql.executeQuery("SELECT sqlite_version()")) {
                result.next();
                int[] version = Arrays.stream(result.getString(1).split("[.]")).mapToInt(Integer::parseInt).toArray();
                if (Arrays.compare(version, new int[] {3, 51, 3}) < 0) {
                    throw new SQLException("SQLite 3.51.3 or newer required");
                }
            }
            try (var mode = sql.executeQuery("PRAGMA journal_mode=WAL")) {
                if (!mode.next() || !"wal".equalsIgnoreCase(mode.getString(1))) {
                    throw new SQLException("WAL unavailable");
                }
            }
            sql.execute("PRAGMA synchronous=FULL");
            try (var sync = sql.executeQuery("PRAGMA synchronous")) {
                if (!sync.next() || sync.getInt(1) != 2) {
                    throw new SQLException("FULL synchronization unavailable");
                }
            }
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS invitations (
                        id TEXT PRIMARY KEY, alias TEXT NOT NULL, code_hash BLOB UNIQUE NOT NULL,
                        expiry_seconds INTEGER NOT NULL, expiry_nanos INTEGER NOT NULL)
                    """);
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS devices (
                        id TEXT PRIMARY KEY, alias TEXT NOT NULL, platform TEXT NOT NULL,
                        capabilities TEXT NOT NULL, first_seen TEXT NOT NULL, credential_hash BLOB,
                        state TEXT NOT NULL CHECK(state IN ('ACTIVE','PAUSED','REVOKED')))
                    """);
        }
    }

    void issue(String id, String alias, byte[] hash, Instant expiry) {
        update("INSERT INTO invitations(id, alias, code_hash, expiry_seconds, expiry_nanos) VALUES(?,?,?,?,?)",
                id, alias, hash, expiry.getEpochSecond(), expiry.getNano());
    }

    boolean cancel(String id) {
        return update("DELETE FROM invitations WHERE id=?", id);
    }

    boolean bind(byte[] codeHash, String id, byte[] credentialHash, String platform, String capabilities, Clock clock) {
        try (var transaction = writer.createStatement()) {
            // 先取得写锁再判断到期，避免等待另一个写者期间跨过截止时刻。
            transaction.execute("BEGIN IMMEDIATE");
            try {
                Instant now = clock.instant();
                String alias = consume(codeHash, now);
                if (alias != null && !update("""
                        INSERT INTO devices(id, alias, platform, capabilities, first_seen, credential_hash, state)
                        VALUES(?,?,?,?,?,?,'ACTIVE')
                        """, id, alias, platform, capabilities, now.toString(), credentialHash)) {
                    throw new SQLException("Device insert was ignored");
                }
                transaction.execute("COMMIT");
                return alias != null;
            } catch (SQLException | RuntimeException failure) {
                try {
                    transaction.execute("ROLLBACK");
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        } catch (SQLException failure) {
            throw storageError(failure);
        }
    }

    private String consume(byte[] hash, Instant now) throws SQLException {
        try (var sql = writer.prepareStatement("""
                DELETE FROM invitations WHERE code_hash=? AND (expiry_seconds, expiry_nanos) > (?,?)
                RETURNING alias
                """)) {
            sql.setBytes(1, hash);
            sql.setLong(2, now.getEpochSecond());
            sql.setInt(3, now.getNano());
            try (var row = sql.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }

    Optional<State> authenticate(String id, byte[] hash) {
        try (var sql = reader.prepareStatement(
                "SELECT state, credential_hash FROM devices WHERE id=? AND state IN ('ACTIVE','PAUSED')")) {
            sql.setString(1, id);
            try (var row = sql.executeQuery()) {
                if (row.next() && MessageDigest.isEqual(row.getBytes(2), hash)) {
                    return Optional.of(State.valueOf(row.getString(1)));
                }
                return Optional.empty();
            }
        } catch (SQLException failure) {
            throw storageError(failure);
        }
    }

    boolean rename(String id, String alias) {
        return update("UPDATE devices SET alias=? WHERE id=? AND state!='REVOKED'", alias, id);
    }

    boolean changeState(String id, State state) {
        if (state == State.REVOKED) {
            return update("UPDATE devices SET state='REVOKED', credential_hash=NULL WHERE id=? AND state!='REVOKED'", id);
        }
        return update("UPDATE devices SET state=? WHERE id=? AND state!='REVOKED' AND state!=?",
                state.name(), id, state.name());
    }

    private boolean update(String statement, Object... values) {
        try (var sql = writer.prepareStatement(statement)) {
            for (int i = 0; i < values.length; i++) {
                sql.setObject(i + 1, values[i]);
            }
            return sql.executeUpdate() == 1;
        } catch (SQLException failure) {
            throw storageError(failure);
        }
    }

    List<DeviceRegistry.Device> devices(DeviceSessions sessions) {
        var devices = new ArrayList<DeviceRegistry.Device>();
        try (var sql = reader.createStatement();
             ResultSet rows = sql.executeQuery("""
                     SELECT id, alias, platform, capabilities, first_seen, state FROM devices ORDER BY rowid
                     """)) {
            while (rows.next()) {
                String id = rows.getString("id");
                String caps = rows.getString("capabilities");
                var snapshot = sessions.snapshot(id);
                devices.add(new DeviceRegistry.Device(id, rows.getString("alias"), rows.getString("platform"),
                        caps.isEmpty() ? List.of() : List.of(caps.split(",")), Instant.parse(rows.getString("first_seen")),
                        State.valueOf(rows.getString("state")), snapshot.lastHeartbeatAt(), snapshot.status()));
            }
            return List.copyOf(devices);
        } catch (SQLException failure) {
            throw storageError(failure);
        }
    }

    private static IllegalStateException storageError(SQLException cause) {
        return new IllegalStateException("Device storage unavailable", cause);
    }

    @Override
    public void close() {
        try (writer; reader) {
            // 两个连接都需要释放，即使其中一个关闭失败。
        } catch (SQLException failure) {
            throw storageError(failure);
        }
    }
}
