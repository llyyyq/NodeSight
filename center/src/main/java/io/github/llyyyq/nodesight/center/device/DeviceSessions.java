package io.github.llyyyq.nodesight.center.device;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

public final class DeviceSessions {
    public record Session(String deviceId, UUID sessionId) {
        public Session {
            validateDeviceId(deviceId);
            Objects.requireNonNull(sessionId);
        }
    }

    /** 当前无连接或从未收到有效心跳时，对应字段为 null。 */
    public record Snapshot(UUID activeSessionId, Instant lastHeartbeatAt, HeartbeatStatus status) {}

    private static final long RECOVERY_NANOS = Duration.ofSeconds(30).toNanos();

    private static final class State {
        // 健康统计不等首心跳写库。授权仍由注册表判定，paused 仅用于只读计数。
        private volatile UUID activeSessionId;
        private volatile Heartbeat lastHeartbeat;
        private volatile boolean paused;
        private Instant persistedAt;
        private boolean restored;
    }

    private final ConcurrentHashMap<String, State> devices = new ConcurrentHashMap<>();
    private final LongSupplier nanoTime;
    private final Clock clock;
    private volatile Long readyNanos;
    private final BiConsumer<String, Instant> persistFirst;

    public DeviceSessions() {
        this(System::nanoTime, Clock.systemUTC());
    }

    public DeviceSessions(LongSupplier nanoTime, Clock clock) {
        this(nanoTime, clock, (id, at) -> {});
    }

    DeviceSessions(LongSupplier nanoTime, Clock clock, BiConsumer<String, Instant> persistFirst) {
        this.nanoTime = Objects.requireNonNull(nanoTime);
        this.persistFirst = persistFirst;
        this.clock = Objects.requireNonNull(clock);
    }

    synchronized void markReady() {
        if (readyNanos == null) {
            readyNanos = nanoTime.getAsLong();
        }
    }

    // 启动时只导入展示时间，不能从持久化数据构造有效会话。
    void restore(String id, Instant persistedAt, boolean paused) {
        var state = new State();
        state.paused = paused;
        state.restored = true;
        state.persistedAt = persistedAt;
        devices.put(id, state);
    }

    // 注册表关闭且不再接收心跳后调用，包含已断开的设备。
    void flush(BiConsumer<String, Instant> save) {
        devices.forEach((id, state) -> {
            if (state.lastHeartbeat != null && !state.lastHeartbeat.receivedAt().equals(state.persistedAt)) {
                save.accept(id, state.lastHeartbeat.receivedAt());
            }
        });
    }

    /** 仅由中心在设备认证成功后调用，返回的句柄绑定到本次连接。 */
    Session connect(String deviceId) {
        return connect(deviceId, false);
    }

    Session connect(String deviceId, boolean paused) {
        var session = new Session(deviceId, UUID.randomUUID());
        var state = devices.computeIfAbsent(deviceId, ignored -> new State());
        synchronized (state) {
            state.paused = paused;
            state.activeSessionId = session.sessionId();
        }
        return session;
    }

    public boolean heartbeat(Session session) {
        return heartbeat(session, clock.instant(), nanoTime.getAsLong());
    }

    boolean heartbeat(Session session, Instant receivedAt, long receivedNanos) {
        var state = devices.get(session.deviceId());
        if (state == null) {
            return false;
        }
        synchronized (state) {
            if (!session.sessionId().equals(state.activeSessionId)) {
                return false;
            }
            // 同一会话的迟到任务不能覆盖更新的接收时间。
            var last = state.lastHeartbeat;
            if (last != null && last.sessionId().equals(session.sessionId()) && receivedNanos - last.receivedNanos() < 0) {
                return false;
            }
            var beat = new Heartbeat(session.sessionId(), Objects.requireNonNull(receivedAt), receivedNanos);
            if (state.persistedAt == null) {
                persistFirst.accept(session.deviceId(), beat.receivedAt());
                state.persistedAt = beat.receivedAt();
            }
            state.lastHeartbeat = beat;
            return true;
        }
    }

    public boolean disconnect(Session session) {
        var state = devices.get(session.deviceId());
        if (state == null) {
            return false;
        }
        synchronized (state) {
            if (!session.sessionId().equals(state.activeSessionId)) {
                return false;
            }
            state.activeSessionId = null;
            return true;
        }
    }

    // 注册表在撤销落库后与接管、心跳、断开互斥调用。
    void forget(String deviceId) {
        devices.remove(deviceId);
    }

    void markPaused(String id, boolean paused) {
        var state = devices.get(id);
        if (state != null) {
            state.paused = paused;
        }
    }

    public record Counts(int activeConnections, int onlineDevices, int recoveringDevices) {}

    Counts counts() {
        int active = 0, online = 0, recovering = 0;
        Long ready = readyNanos;
        long now = nanoTime.getAsLong();
        for (var state : devices.values()) {
            var session = state.activeSessionId;
            if (session != null) {
                active++;
            }
            if (state.paused) {
                continue;
            }
            var beat = state.lastHeartbeat;
            if (beat != null && beat.status(session, now) == HeartbeatStatus.ONLINE) {
                online++;
            } else if (beat == null && state.restored && (ready == null || now - ready < RECOVERY_NANOS)) {
                recovering++;
            }
        }
        return new Counts(active, online, recovering);
    }

    public Snapshot snapshot(String deviceId) {
        validateDeviceId(deviceId);
        var state = devices.get(deviceId);
        if (state == null) {
            return new Snapshot(null, null, HeartbeatStatus.WAITING_FOR_HEARTBEAT);
        }
        // 在同一设备锁内取时，避免用换代后的时间判断旧会话。
        synchronized (state) {
            var last = state.lastHeartbeat;
            if (last == null && state.persistedAt != null) {
                Long ready = readyNanos;
                var status = ready == null || nanoTime.getAsLong() - ready < RECOVERY_NANOS
                        ? HeartbeatStatus.RECOVERING : HeartbeatStatus.REPORT_TIMEOUT;
                return new Snapshot(state.activeSessionId, state.persistedAt, status);
            }
            if (last == null) {
                return new Snapshot(state.activeSessionId, null, HeartbeatStatus.WAITING_FOR_HEARTBEAT);
            }
            return new Snapshot(state.activeSessionId, last.receivedAt(),
                    last.status(state.activeSessionId, nanoTime.getAsLong()));
        }
    }

    private static void validateDeviceId(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            throw new IllegalArgumentException("deviceId must not be blank");
        }
    }
}
