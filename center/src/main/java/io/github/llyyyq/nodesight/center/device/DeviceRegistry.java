package io.github.llyyyq.nodesight.center.device;

import io.github.llyyyq.nodesight.center.telemetry.CpuHistory;
import io.github.llyyyq.nodesight.center.telemetry.CpuSample;
import io.github.llyyyq.nodesight.center.telemetry.Memory;
import io.github.llyyyq.nodesight.center.telemetry.HostMetrics;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

public final class DeviceRegistry implements DeviceAccess, AutoCloseable {
    public record Invitation(String id, String code, Instant expiresAt) {
        @Override
        public String toString() {
            return "Invitation[id=" + id + ", expiresAt=" + expiresAt + "]";
        }
    }

    public record Device(String deviceId, String alias, String platform, List<String> capabilities,
                         Instant firstSeenAt, State state, Instant lastHeartbeatAt, HeartbeatStatus heartbeatStatus) {}

    private static final class Connection {
        private Permission permission;
        private final List<String> metrics;
        private final Consumer<Permission> notify;
        private final Runnable close;
        private final DeviceSessions.Session session;

        private Connection(DeviceSessions.Session session, DeviceStore.Authorization auth,
                           Runnable close, Consumer<Permission> notify) {
            this.session = session;
            this.permission = new Permission(auth.state(), 1);
            this.metrics = auth.metrics();
            this.notify = notify;
            this.close = close;
        }
    }

    private static final Pattern CAPABILITY = Pattern.compile("[a-z][a-z0-9._-]{0,31}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private final CpuInbox cpu;
    private final DeviceStore store;
    private final Clock clock;
    private final LongSupplier nanoTime;
    private final DeviceSessions sessions;
    // 管理操作由注册表串行化。心跳只锁当前连接，首次落库不会阻塞其他设备的普通心跳。
    private final ConcurrentHashMap<String, Connection> connections = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public static DeviceRegistry open(Path database) {
        return open(database, Clock.systemUTC());
    }

    public static DeviceRegistry open(Path database, Clock clock) {
        return open(database, clock, System::nanoTime);
    }

    static DeviceRegistry open(Path database, Clock clock, LongSupplier nanoTime) {
        return new DeviceRegistry(database, clock, nanoTime);
    }

    private DeviceRegistry(Path database, Clock clock, LongSupplier nanoTime) {
        this.clock = Objects.requireNonNull(clock);
        this.nanoTime = Objects.requireNonNull(nanoTime);
        store = new DeviceStore(database);
        try {
            sessions = new DeviceSessions(nanoTime, clock, store::saveHeartbeat);
            store.restore(sessions);
            cpu = new CpuInbox(new CpuHistory(database, clock, point -> true), clock, nanoTime);
        } catch (java.sql.SQLException failure) {
            store.close();
            throw new IllegalStateException("Metric storage unavailable", failure);
        } catch (RuntimeException failure) {
            store.close();
            throw failure;
        }
    }

    /** 网络入口开始接收连接后调用，仅首次通知启动恢复计时。 */
    public void markReady() {
        sessions.markReady();
    }

    public synchronized Invitation issue(String alias) {
        validateAlias(alias);
        var invitation = new Invitation(UUID.randomUUID().toString(), token(16), clock.instant().plusSeconds(600));
        store.issue(invitation.id(), alias, digest(invitation.code()), invitation.expiresAt());
        return invitation;
    }

    public synchronized boolean cancel(String id) {
        return store.cancel(id);
    }

    @Override
    public Optional<Registration> bind(String code, String platform, List<String> capabilities) {
        if (code == null || code.length() != 22 || !("windows".equals(platform) || "linux".equals(platform))
                || capabilities == null || capabilities.size() > 16) {
            return Optional.empty();
        }
        var seen = new LinkedHashSet<String>();
        for (String capability : capabilities) {
            if (capability == null || !CAPABILITY.matcher(capability).matches() || !seen.add(capability)) {
                return Optional.empty();
            }
        }
        var device = new Registration(UUID.randomUUID().toString(), token(32));
        // 绑定与关闭共用写连接的锁，不持有认证、换代和断开使用的注册表锁。
        synchronized (store) {
            if (closed) {
                return Optional.empty();
            }
            boolean bound = store.bind(digest(code), device.deviceId(), digest(device.credential()),
                    platform, String.join(",", seen), clock);
            return bound ? Optional.of(device) : Optional.empty();
        }
    }

    public DeviceSessions.Counts sessionCounts() {
        return sessions.counts();
    }

    public MetricHealth metricHealth() {
        return cpu.health();
    }

    public synchronized List<Device> devices() {
        return store.devices(sessions);
    }

    public synchronized boolean rename(String deviceId, String alias) {
        validateAlias(alias);
        return store.rename(deviceId, alias);
    }

    public boolean pause(String deviceId) {
        return changeState(deviceId, State.PAUSED);
    }

    public boolean resume(String deviceId) {
        return changeState(deviceId, State.ACTIVE);
    }

    public record Freshness(Instant at, String status) {}

    public record HostView(HostMetrics latest, Freshness disk, Freshness rx, Freshness tx, Freshness tcp) {}

    public record CpuView(Double percent, Instant receivedAt, String status, long dropped,
                          Memory memory, Instant lastMemoryAt, String memoryStatus, HostView host) {}

    public synchronized CpuView cpu(String id) {
        return cpu.view(id, sessions.snapshot(id).status() == HeartbeatStatus.ONLINE);
    }

    public List<CpuSample> history(String id, int minutes) {
        if (minutes < 1 || minutes > 1440) {
            throw new IllegalArgumentException("Invalid history window");
        }
        return cpu.history(id, minutes);
    }

    @Override
    public List<String> metricCapabilities(DeviceSessions.Session session) {
        var current = connections.get(session.deviceId());
        return current != null && current.session.equals(session) ? current.metrics : List.of();
    }

    @Override
    public CompletableFuture<MetricReply> metric(DeviceSessions.Session session, CpuSample sample, long nanos) {
        var metrics = metricCapabilities(session);
        var host = sample.host();
        if (!metrics.contains("cpu")
                || !sample.memory().equals(Memory.NONE) && !metrics.contains("memory")
                || host.disk() != null && !metrics.contains("disk")
                || host.network() != null && !metrics.contains("network")
                || host.tcp() != null && !metrics.contains("tcp")) {
            return CompletableFuture.completedFuture(new MetricReply(MetricResult.REJECTED));
        }
        return cpu.offer(session, sample, nanos);
    }

    @Override
    public void stopMetrics(DeviceSessions.Session session) {
        cpu.change(session.deviceId(), session, null, () -> true);
    }

    private boolean changeState(String id, State state) {
        Connection connection;
        Permission next;
        synchronized (this) {
            connection = connections.get(id);
            synchronized (connection == null ? this : connection) {
                if (connection != null && connection.permission.state() == state) {
                    return false;
                }
                next = connection == null ? null
                        : new Permission(state, Math.incrementExact(connection.permission.epoch()));
                if (!persistState(id, state, next)) {
                    return false;
                }
                if (connection != null) {
                    connection.permission = next;
                }
                sessions.markPaused(id, state == State.PAUSED);
            }
        }
        if (connection != null) {
            try {
                connection.notify.accept(next);
            } catch (RuntimeException failure) {
                System.getLogger(DeviceRegistry.class.getName()).log(System.Logger.Level.WARNING,
                        "Device state notification failed");
            }
        }
        return true;
    }

    private boolean persistState(String id, State state, Permission next) {
        cpu.authorizing(true);
        try {
            return cpu.change(id, null, next, () -> store.changeState(id, state));
        } finally {
            cpu.authorizing(false);
        }
    }

    public boolean revoke(String deviceId) {
        Connection previous;
        synchronized (this) {
            previous = connections.get(deviceId);
            synchronized (previous == null ? this : previous) {
                if (!persistState(deviceId, State.REVOKED, null)) {
                    return false;
                }
                sessions.forget(deviceId);
                connections.remove(deviceId);
            }
        }
        closeConnection(previous);
        return true;
    }

    @Override
    public synchronized boolean accepts(String deviceId, String credential) {
        return authenticate(deviceId, credential).isPresent();
    }

    private Optional<DeviceStore.Authorization> authenticate(String id, String credential) {
        if (closed || id == null || id.length() != 36 || credential == null || credential.length() != 43) {
            return Optional.empty();
        }
        return store.authenticate(id, digest(credential));
    }

    @Override
    public Optional<DeviceSessions.Session> connect(String deviceId, String credential, Runnable closeConnection,
                                                    Consumer<Permission> notify) {
        Objects.requireNonNull(notify);
        Objects.requireNonNull(closeConnection);
        DeviceSessions.Session session;
        Connection previous;
        synchronized (this) {
            var auth = authenticate(deviceId, credential);
            if (auth.isEmpty()) {
                return Optional.empty();
            }
            previous = connections.get(deviceId);
            if (previous != null) {
                stopMetrics(previous.session);
            }
            session = sessions.connect(deviceId, auth.get().state() == State.PAUSED);
            connections.put(deviceId, new Connection(session, auth.get(), closeConnection, notify));
            cpu.attach(session, auth.get().state() == State.ACTIVE);
        }
        closeConnection(previous);
        // 关闭旧连接期间可能再次发生换代、断开或撤销。
        synchronized (this) {
            if (!connections.containsKey(deviceId)
                    || !session.sessionId().equals(sessions.snapshot(deviceId).activeSessionId())) {
                return Optional.empty();
            }
            return Optional.of(session);
        }
    }

    @Override
    public Optional<State> heartbeat(DeviceSessions.Session session) {
        return heartbeat(session, clock.instant(), nanoTime.getAsLong());
    }

    /** 只接受中心在入队前采集的 UTC 时刻与同进程单调时间。 */
    @Override
    public Optional<Permission> heartbeatPermission(DeviceSessions.Session session, Instant receivedAt, long receivedNanos) {
        var current = connections.get(session.deviceId());
        if (current == null) {
            return Optional.empty();
        }
        synchronized (current) {
            if (current != connections.get(session.deviceId())
                    || !sessions.heartbeat(session, receivedAt, receivedNanos)) {
                return Optional.empty();
            }
            return Optional.of(current.permission);
        }
    }

    @Override
    public synchronized void disconnect(DeviceSessions.Session session) {
        stopMetrics(session);
        if (sessions.disconnect(session)) {
            connections.remove(session.deviceId());
        }
    }

    private static void closeConnection(Connection previous) {
        if (previous != null) {
            try {
                previous.close.run();
            } catch (RuntimeException failure) {
                // 授权已失效，回调失败不能回滚换代，也不能记录可能携带凭据的异常。
                System.getLogger(DeviceRegistry.class.getName()).log(System.Logger.Level.WARNING,
                        "Device connection close failed");
            }
        }
    }

    @Override
    public void close() {
        List<Connection> active = null;
        try {
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
                active = List.copyOf(connections.values());
                connections.forEach((id, connection) -> {
                    synchronized (connection) {
                        stopMetrics(connection.session);
                        connections.remove(id);
                    }
                });
                synchronized (store) {
                    try (store) {
                        store.flush(sessions);
                    }
                }
            }
        } finally {
            if (active != null) {
                active.forEach(DeviceRegistry::closeConnection);
                cpu.close();
            }
        }
    }

    private static void validateAlias(String alias) {
        if (alias == null || alias.isBlank() || alias.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid alias");
        }
    }

    private static String token(int size) {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }
}
