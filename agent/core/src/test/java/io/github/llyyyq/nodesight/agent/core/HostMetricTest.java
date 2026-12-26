package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;
import static org.junit.jupiter.api.Assertions.*;

class HostMetricTest {
    private final Instant time = Instant.parse("2026-12-23T02:24:05Z");

    @Test
    void sharedFullFrame() throws Exception {
        var expected = parse(Files.readString(Path.of("../../contracts/examples/metric-v2-full.json")));
        var sample = new HostSample(new CpuSampler.Value(42.5), new MemorySampler.Value(8589934592L, 2147483648L),
                new DiskSampler.Value(53687091200L, 0),
                new NetworkSampler.Sample(new NetworkSampler.Value(0), new NetworkSampler.Value(12.25)),
                new TcpSampler.Value(0));
        var actual = parse(sample.encode("demo-device-01", "demo-session-01", 1, 1, time));
        assertEquals(expected.path("metrics").path("networkRxBytesPerSec").doubleValue(),
                actual.path("metrics").required("networkRxBytesPerSec").doubleValue());
        expected.withObject("/metrics").put("networkRxBytesPerSec", 0.0);
        assertEquals(expected, actual);
        assertThrows(java.io.IOException.class, () -> sample.encode("界".repeat(1400), "s", 1, 1, time));
    }

    @Test
    void independentDirectionsAndCapabilities() throws Exception {
        var zero = new NetworkSampler.Value(0);
        for (boolean rx : new boolean[]{false, true}) {
            var rates = new NetworkSampler.Sample(rx ? zero : NetworkSampler.Missing.RESET,
                    rx ? NetworkSampler.Missing.BASELINE : zero);
            var sample = new HostSample(CpuSampler.Missing.DENIED, null, DiskSampler.Missing.DENIED,
                    rates, TcpSampler.Missing.TIMEOUT);
            var frame = parse(sample.encode("d", "s", 1, 1, time));
            var values = frame.required("metrics");
            var reasons = frame.required("missingReasons");
            assertEquals(1, values.size());
            assertEquals(0, values.required(rx ? "networkRxBytesPerSec" : "networkTxBytesPerSec").doubleValue());
            assertEquals(4, reasons.size());
            assertEquals("NO_INTERVAL", field(reasons, rx ? "networkTxBytesPerSec" : "networkRxBytesPerSec"));
            assertEquals("PERMISSION_DENIED", field(reasons, "disk"));
            assertEquals("UNAVAILABLE", field(reasons, "tcpEstablished"));
        }
        for (int mask = 0; mask < 16; mask++) {
            var sample = new HostSample(new CpuSampler.Value(0), (mask & 1) == 0 ? null : MemorySampler.Missing.DENIED,
                    (mask & 2) == 0 ? null : DiskSampler.Missing.READ_FAILED,
                    (mask & 4) == 0 ? null : new NetworkSampler.Sample(NetworkSampler.Missing.DENIED, NetworkSampler.Missing.DOWN),
                    (mask & 8) == 0 ? null : TcpSampler.Missing.DENIED);
            var frame = parse(sample.encode("d", "s", 1, 1, time));
            var reasons = frame.path("missingReasons");
            assertEquals(1, frame.required("metrics").size());
            assertEquals((mask & 1) != 0, reasons.has("memory"));
            assertEquals((mask & 2) != 0, reasons.has("disk"));
            assertEquals((mask & 4) != 0, reasons.has("networkRxBytesPerSec"));
            assertEquals((mask & 4) != 0, reasons.has("networkTxBytesPerSec"));
            assertEquals((mask & 8) != 0, reasons.has("tcpEstablished"));
        }
    }
}
