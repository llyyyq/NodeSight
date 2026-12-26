package io.github.llyyyq.nodesight.center;

import io.github.llyyyq.nodesight.center.device.MetricHealth;
import org.junit.jupiter.api.Test;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.MemoryUsage;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CenterHealthTest {
    @Test
    void d05AllReasonsHaveStableOrderAndUnknownSourcesAreIsolated() {
        var stats = new MetricHealth(4, 4, null, 1, 2, true, true, 1, false, 1e9, 1_000_000_000, 1_000_000_000);
        var line = new CenterHealth(() -> { throw new IllegalStateException("secret"); },
                () -> stats, () -> 4, () -> { throw new SecurityException("secret"); }).line();
        assertTrue(line.startsWith("activeConnections=UNKNOWN onlineDevices=UNKNOWN recoveringDevices=UNKNOWN"));
        assertTrue(line.contains("jvmHeapUsedBytes=UNKNOWN jvmHeapMaxBytes=UNKNOWN jvmGcCount=UNKNOWN jvmGcTimeMs=UNKNOWN"));
        assertFalse(line.contains("secret"));
        assertTrue(line.endsWith("dataMayBeDelayed=true delayReasons=METRIC_QUEUE_BACKLOG,CONTROL_QUEUE_BACKLOG,"
                + "RECENT_DROPS,RECENT_STORAGE_ERROR,HIGH_PROCESSING_LATENCY"));
        var partial = new CenterHealth(() -> null, () -> { throw new IllegalStateException("secret"); },
                () -> 3, () -> null).line();
        assertTrue(partial.contains("pendingMetrics=UNKNOWN pendingControl=3"));
        assertTrue(partial.contains("latency1mCount=UNKNOWN"));
        assertTrue(partial.endsWith("dataMayBeDelayed=false delayReasons=-"));
        assertFalse(partial.contains("secret"));
    }

    @Test
    void d05UndefinedGcOrHeapFieldsDoNotBecomeZeroOrPartialSums() {
        var zero = new MemoryUsage(-1, 0, 0, -1);
        assertEquals(new CenterHealth.Jvm(0L, null, null, null), CenterHealth.Jvm.from(zero, List.of()));
        assertEquals(new CenterHealth.Jvm(0L, null, 0L, 0L),
                CenterHealth.Jvm.from(zero, List.of(new Collector(0, 0))));
        assertEquals(new CenterHealth.Jvm(null, null, null, 7L),
                CenterHealth.Jvm.from(null, List.of(new Collector(4, 3), new Collector(-1, 4))));
        assertEquals(new CenterHealth.Jvm(3L, 9L, 5L, null),
                CenterHealth.Jvm.from(new MemoryUsage(0, 3, 8, 9), List.of(new Collector(2, 1), new Collector(3, -1))));
    }

    private record Collector(long count, long time) implements GarbageCollectorMXBean {
        public long getCollectionCount() { return count; }
        public long getCollectionTime() { return time; }
        public String getName() { return "test"; }
        public boolean isValid() { return true; }
        public String[] getMemoryPoolNames() { return new String[0]; }
        public javax.management.ObjectName getObjectName() { return null; }
    }
}
