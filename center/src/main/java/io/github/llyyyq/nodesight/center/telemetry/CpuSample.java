package io.github.llyyyq.nodesight.center.telemetry;

import java.time.Instant;
import java.util.Objects;

public record CpuSample(String deviceId, String sessionId, long sequence, Instant sampledAt,
                        Instant receivedAt, Double cpuPercent, Missing missing, long epoch, Memory memory,
                        HostMetrics host) {
    public CpuSample(String deviceId, String sessionId, long sequence, Instant sampledAt,
                     Instant receivedAt, Double cpuPercent, Missing missing, long epoch, Memory memory) {
        this(deviceId, sessionId, sequence, sampledAt, receivedAt, cpuPercent, missing, epoch, memory, HostMetrics.NONE);
    }

    public CpuSample(String deviceId, String sessionId, long sequence, Instant sampledAt,
                     Instant receivedAt, Double cpuPercent, Missing missing, long epoch) {
        this(deviceId, sessionId, sequence, sampledAt, receivedAt, cpuPercent, missing, epoch, Memory.NONE);
    }

    public CpuSample(String deviceId, String sessionId, long sequence, Instant sampledAt,
                     Instant receivedAt, Double cpuPercent, Missing missing) {
        this(deviceId, sessionId, sequence, sampledAt, receivedAt, cpuPercent, missing, 1);
    }

    public enum Missing { NO_INTERVAL, PERMISSION_DENIED, UNAVAILABLE }

    public CpuSample {
        if (deviceId == null || deviceId.isBlank() || sessionId == null || sessionId.isBlank() || sequence <= 0 || epoch <= 0) {
            throw new IllegalArgumentException("Invalid CPU sample identity");
        }
        Objects.requireNonNull(memory);
        Objects.requireNonNull(host);
        Objects.requireNonNull(sampledAt);
        Objects.requireNonNull(receivedAt);
        if ((cpuPercent == null) == (missing == null)) {
            throw new IllegalArgumentException("Provide either CPU percent or a missing reason");
        }
        if (cpuPercent != null) {
            if (!Double.isFinite(cpuPercent) || cpuPercent < 0 || cpuPercent > 100) {
                throw new IllegalArgumentException("Invalid CPU percent");
            }
            if (cpuPercent == 0) {
                cpuPercent = 0d;
            }
        }
    }

    /** 以中心 UTC 时间评估已存样本的新鲜度，缺失点本身不提供有效值。 */
    public boolean staleAt(Instant now) {
        return missing != null || now.isAfter(receivedAt.plusSeconds(15));
    }

    boolean samePayload(CpuSample other) {
        return epoch == other.epoch && sampledAt.equals(other.sampledAt) && Objects.equals(cpuPercent, other.cpuPercent)
                && missing == other.missing && memory.equals(other.memory) && host.equals(other.host);
    }
}
