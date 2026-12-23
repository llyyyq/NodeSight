package io.github.llyyyq.nodesight.center.device;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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

    private static final class State {
        private UUID activeSessionId;
        private Heartbeat lastHeartbeat;
    }

    private final ConcurrentHashMap<String, State> devices = new ConcurrentHashMap<>();
    private final LongSupplier nanoTime;
    private final Clock clock;

    public DeviceSessions() {
        this(System::nanoTime, Clock.systemUTC());
    }

    public DeviceSessions(LongSupplier nanoTime, Clock clock) {
        this.nanoTime = Objects.requireNonNull(nanoTime);
        this.clock = Objects.requireNonNull(clock);
    }

    /** 仅由中心在设备认证成功后调用，返回的句柄绑定到本次连接。 */
    Session connect(String deviceId) {
        var session = new Session(deviceId, UUID.randomUUID());
        var state = devices.computeIfAbsent(deviceId, ignored -> new State());
        synchronized (state) {
            state.activeSessionId = session.sessionId();
        }
        return session;
    }

    public boolean heartbeat(Session session) {
        var state = devices.get(session.deviceId());
        if (state == null) {
            return false;
        }
        synchronized (state) {
            if (!session.sessionId().equals(state.activeSessionId)) {
                return false;
            }
            state.lastHeartbeat = new Heartbeat(session.sessionId(), clock.instant(), nanoTime.getAsLong());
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

    public Snapshot snapshot(String deviceId) {
        validateDeviceId(deviceId);
        var state = devices.get(deviceId);
        if (state == null) {
            return new Snapshot(null, null, HeartbeatStatus.WAITING_FOR_HEARTBEAT);
        }
        // 在同一设备锁内取时，避免用换代后的时间判断旧会话。
        synchronized (state) {
            var last = state.lastHeartbeat;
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
