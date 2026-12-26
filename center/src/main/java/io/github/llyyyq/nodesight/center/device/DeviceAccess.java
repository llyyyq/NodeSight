package io.github.llyyyq.nodesight.center.device;

import io.github.llyyyq.nodesight.center.telemetry.CpuSample;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** 只向设备接入层开放的操作。所有者管理从本机控制台进入。 */
public interface DeviceAccess {
    enum State {
        ACTIVE, PAUSED, REVOKED
    }

    /** 仅在兑换成功后返回一次，禁止把凭证写入日志或设备列表。 */
    record Registration(String deviceId, String credential) {
        @Override
        public String toString() {
            return "Registration[deviceId=" + deviceId + ", credential=<redacted>]";
        }
    }

    Optional<Registration> bind(String code, String platform, List<String> capabilities);

    /** 在 WebSocket 升级前检查，不能改变已经在线的会话。 */
    boolean accepts(String deviceId, String credential);

    /** 握手成功后再次验证。换代或撤销时调用与原连接绑定的关闭回调。 */
    default Optional<DeviceSessions.Session> connect(String deviceId, String credential, Runnable closeConnection) {
        return connect(deviceId, credential, closeConnection, ignored -> {});
    }

    Optional<DeviceSessions.Session> connect(String id, String credential, Runnable close, Consumer<Permission> notify);

    /** 旧会话或已撤销的设备返回空。暂停的设备仍然接受心跳。 */
    Optional<State> heartbeat(DeviceSessions.Session session);

    /** 异步上报保留中心入队前采集的 UTC 和同进程单调时间，不能用处理时刻替代。 */
    default Optional<State> heartbeat(DeviceSessions.Session session, Instant receivedAt, long receivedNanos) {
        return heartbeatPermission(session, receivedAt, receivedNanos).map(Permission::state);
    }

    record Permission(State state, long epoch) {}

    List<String> metricCapabilities(DeviceSessions.Session session);

    Optional<Permission> heartbeatPermission(DeviceSessions.Session session, Instant at, long nanos);

    enum MetricResult { ACCEPTED, DUPLICATE, CONFLICT, PAUSED, PERMIT_EXPIRED, STALE_EXPIRED, BUSY, STORAGE_ERROR, REJECTED }

    record MetricReply(MetricResult status, Permission permission) {
        public MetricReply(MetricResult status) {
            this(status, null);
        }
    }

    default CompletableFuture<MetricReply> metric(
            DeviceSessions.Session session, CpuSample sample, long nanos) {
        return CompletableFuture.completedFuture(new MetricReply(MetricResult.REJECTED));
    }

    default void stopMetrics(DeviceSessions.Session session) {}

    void disconnect(DeviceSessions.Session session);
}
