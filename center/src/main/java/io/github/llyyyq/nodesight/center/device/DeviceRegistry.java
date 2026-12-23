package io.github.llyyyq.nodesight.center.device;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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

    private record Connection(State state, Runnable close) {}

    private static final Pattern CAPABILITY = Pattern.compile("[a-z][a-z0-9._-]{0,31}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private final DeviceStore store;
    private final Clock clock;
    private final DeviceSessions sessions;
    // 管理操作先锁注册表，再锁连接表。心跳与断开只访问连接表，不等待绑定事务。
    private final Map<String, Connection> connections = new HashMap<>();
    private boolean closed;

    public static DeviceRegistry open(Path database) {
        return open(database, Clock.systemUTC());
    }

    public static DeviceRegistry open(Path database, Clock clock) {
        return new DeviceRegistry(database, clock);
    }

    private DeviceRegistry(Path database, Clock clock) {
        this.clock = Objects.requireNonNull(clock);
        sessions = new DeviceSessions(System::nanoTime, clock);
        store = new DeviceStore(database);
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
    public synchronized Optional<Registration> bind(String code, String platform, List<String> capabilities) {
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
        boolean bound = store.bind(digest(code), device.deviceId(), digest(device.credential()),
                platform, String.join(",", seen), clock);
        return bound ? Optional.of(device) : Optional.empty();
    }

    public synchronized List<Device> devices() {
        return store.devices(sessions);
    }

    public synchronized boolean rename(String deviceId, String alias) {
        validateAlias(alias);
        return store.rename(deviceId, alias);
    }

    public synchronized boolean pause(String deviceId) {
        return changeState(deviceId, State.PAUSED);
    }

    public synchronized boolean resume(String deviceId) {
        return changeState(deviceId, State.ACTIVE);
    }

    private boolean changeState(String id, State state) {
        synchronized (connections) {
            if (!store.changeState(id, state)) {
                return false;
            }
            connections.computeIfPresent(id, (key, current) -> new Connection(state, current.close()));
            return true;
        }
    }

    public boolean revoke(String deviceId) {
        Connection previous;
        synchronized (this) {
            synchronized (connections) {
                if (!store.changeState(deviceId, State.REVOKED)) {
                    return false;
                }
                sessions.forget(deviceId);
                previous = connections.remove(deviceId);
            }
        }
        closeConnection(previous);
        return true;
    }

    @Override
    public synchronized boolean accepts(String deviceId, String credential) {
        return authenticate(deviceId, credential).isPresent();
    }

    private Optional<State> authenticate(String id, String credential) {
        if (closed || id == null || id.length() != 36 || credential == null || credential.length() != 43) {
            return Optional.empty();
        }
        return store.authenticate(id, digest(credential));
    }

    @Override
    public Optional<DeviceSessions.Session> connect(String deviceId, String credential, Runnable closeConnection) {
        Objects.requireNonNull(closeConnection);
        DeviceSessions.Session session;
        Connection previous;
        synchronized (this) {
            var state = authenticate(deviceId, credential);
            if (state.isEmpty()) {
                return Optional.empty();
            }
            synchronized (connections) {
                session = sessions.connect(deviceId);
                previous = connections.put(deviceId, new Connection(state.get(), closeConnection));
            }
        }
        closeConnection(previous);
        // 关闭旧连接期间可能再次发生换代、断开或撤销。
        synchronized (connections) {
            if (!connections.containsKey(deviceId)
                    || !session.sessionId().equals(sessions.snapshot(deviceId).activeSessionId())) {
                return Optional.empty();
            }
            return Optional.of(session);
        }
    }

    @Override
    public Optional<State> heartbeat(DeviceSessions.Session session) {
        synchronized (connections) {
            var current = connections.get(session.deviceId());
            if (current == null || !sessions.heartbeat(session)) {
                return Optional.empty();
            }
            return Optional.of(current.state());
        }
    }

    @Override
    public void disconnect(DeviceSessions.Session session) {
        synchronized (connections) {
            if (sessions.disconnect(session)) {
                connections.remove(session.deviceId());
            }
        }
    }

    private static void closeConnection(Connection previous) {
        if (previous != null) {
            try {
                previous.close().run();
            } catch (RuntimeException failure) {
                // 授权已失效，回调失败不能回滚换代，也不能记录可能携带凭据的异常。
                System.getLogger(DeviceRegistry.class.getName()).log(System.Logger.Level.WARNING,
                        "Device connection close failed");
            }
        }
    }

    @Override
    public void close() {
        List<Connection> active = List.of();
        try {
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
                synchronized (connections) {
                    active = List.copyOf(connections.values());
                    connections.clear();
                }
                store.close();
            }
        } finally {
            active.forEach(DeviceRegistry::closeConnection);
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
