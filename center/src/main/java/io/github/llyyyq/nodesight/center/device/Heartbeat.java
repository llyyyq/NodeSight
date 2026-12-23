package io.github.llyyyq.nodesight.center.device;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

record Heartbeat(UUID sessionId, Instant receivedAt, long receivedNanos) {
    private static final long REPORT_TIMEOUT_NANOS = Duration.ofSeconds(30).toNanos();

    HeartbeatStatus status(UUID activeSessionId, long nowNanos) {
        if (nowNanos - receivedNanos >= REPORT_TIMEOUT_NANOS) {
            return HeartbeatStatus.REPORT_TIMEOUT;
        }
        return sessionId.equals(activeSessionId)
                ? HeartbeatStatus.ONLINE
                : HeartbeatStatus.WAITING_FOR_HEARTBEAT;
    }
}
