package io.github.llyyyq.nodesight.agent.core;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** 可选项为 null 表示未授权；已授权但无值必须提供缺失枚举。 */
record HostSample(CpuSampler.Sample cpu, MemorySampler.Sample memory, DiskSampler.Sample disk,
                  NetworkSampler.Sample network, TcpSampler.Sample tcp) {
    String encode(String device, String session, long epoch, long sequence, Instant time) throws IOException {
        var frame = (ObjectNode) (memory == null
                ? Protocol.metric(device, session, epoch, sequence, time, cpu)
                : Protocol.metric(device, session, epoch, sequence, time, cpu, memory));
        var metrics = frame.withObject("/metrics");
        switch (disk) {
            case DiskSampler.Value(long total, long available) -> metrics
                    .put("diskTotalBytes", total).put("diskAvailableBytes", available);
            case DiskSampler.Missing missing -> frame.withObject("/missingReasons").put("disk",
                    missing == DiskSampler.Missing.DENIED ? "PERMISSION_DENIED" : "UNAVAILABLE");
            case null -> { }
        }
        if (network != null) {
            rate(frame, "networkRxBytesPerSec", network.networkRxBytesPerSec());
            rate(frame, "networkTxBytesPerSec", network.networkTxBytesPerSec());
        }
        switch (tcp) {
            case TcpSampler.Value(long count) -> metrics.put("tcpEstablished", count);
            case TcpSampler.Missing missing -> frame.withObject("/missingReasons").put("tcpEstablished",
                    missing == TcpSampler.Missing.DENIED ? "PERMISSION_DENIED" : "UNAVAILABLE");
            case null -> { }
        }
        String text = frame.toString();
        Protocol.require(text.getBytes(StandardCharsets.UTF_8).length <= 4096);
        return text;
    }

    private static void rate(ObjectNode frame, String key, NetworkSampler.Rate rate) {
        switch (rate) {
            case NetworkSampler.Value(double value) -> frame.withObject("/metrics").put(key, value);
            case NetworkSampler.Missing reason -> frame.withObject("/missingReasons").put(key, switch (reason) {
                case RESET, BASELINE, INVALID_INTERVAL -> "NO_INTERVAL";
                case DENIED -> "PERMISSION_DENIED";
                default -> "UNAVAILABLE";
            });
        }
    }
}
