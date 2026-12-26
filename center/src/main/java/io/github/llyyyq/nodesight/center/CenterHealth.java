package io.github.llyyyq.nodesight.center;

import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import io.github.llyyyq.nodesight.center.device.DeviceSessions.Counts;
import io.github.llyyyq.nodesight.center.device.MetricHealth;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/** 只在本机终端查询时读取各来源。单项失败不影响其他观测，也不输出异常详情。 */
record CenterHealth(Supplier<Counts> sessions, Supplier<MetricHealth> metrics,
                    Supplier<Integer> control, Supplier<Jvm> jvm) {
    CenterHealth(DeviceRegistry registry, Supplier<Integer> control) {
        this(registry::sessionCounts, registry::metricHealth, control, Jvm::read);
    }

    private static <T> T read(Supplier<T> source) {
        try {
            return source.get();
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    record Jvm(Long used, Long max, Long count, Long time) {
        static Jvm read() {
            var heap = CenterHealth.read(() -> ManagementFactory.getMemoryMXBean().getHeapMemoryUsage());
            var collectors = CenterHealth.read(ManagementFactory::getGarbageCollectorMXBeans);
            return from(heap, collectors);
        }

        static Jvm from(MemoryUsage heap, List<GarbageCollectorMXBean> collectors) {
            return new Jvm(heap == null ? null : heap.getUsed(), heap == null || heap.getMax() < 0 ? null : heap.getMax(),
                    sum(collectors, GarbageCollectorMXBean::getCollectionCount),
                    sum(collectors, GarbageCollectorMXBean::getCollectionTime));
        }

        private static Long sum(List<GarbageCollectorMXBean> collectors, ToLongFunction<GarbageCollectorMXBean> value) {
            if (collectors == null || collectors.isEmpty()) {
                return null;
            }
            return CenterHealth.read(() -> {
                long total = 0;
                for (var collector : collectors) {
                    long n = value.applyAsLong(collector);
                    if (n < 0) {
                        return null;
                    }
                    total = Math.addExact(total, n);
                }
                return total;
            });
        }
    }

    String line() {
        var devices = read(sessions);
        var m = read(metrics);
        var waiting = read(control);
        var vm = read(jvm);
        var out = new StringJoiner(" ");
        add(out, "activeConnections", devices == null ? null : devices.activeConnections());
        add(out, "onlineDevices", devices == null ? null : devices.onlineDevices());
        add(out, "recoveringDevices", devices == null ? null : devices.recoveringDevices());
        add(out, "lastMetricCommittedAt", m == null ? null : m.committedAt());
        add(out, "pendingMetrics", m == null ? null : m.pending());
        add(out, "pendingControl", waiting);
        add(out, "droppedMetricsTotal", m == null ? null : m.dropped());
        add(out, "storageErrorsTotal", m == null ? null : m.errors());
        add(out, "activeTasks", null);
        add(out, "jvmHeapUsedBytes", vm == null ? null : vm.used());
        add(out, "jvmHeapMaxBytes", vm == null ? null : vm.max());
        add(out, "jvmGcCount", vm == null ? null : vm.count());
        add(out, "jvmGcTimeMs", vm == null ? null : vm.time());
        add(out, "latency1mCount", m == null ? null : m.count());
        boolean empty = m == null || m.count() == 0;
        add(out, "latency1mAvgMs", empty ? null : m.averageNanos() / 1e6);
        add(out, "latency1mP95Ms", empty ? null : m.p95Nanos() / 1e6);
        add(out, "latency1mMaxMs", empty ? null : m.maxNanos() / 1e6);
        add(out, "latency1mTruncated", m == null ? null : m.truncated());
        var reasons = new ArrayList<String>();
        if (m != null && m.backlog()) reasons.add("METRIC_QUEUE_BACKLOG");
        if (waiting != null && waiting >= 4) reasons.add("CONTROL_QUEUE_BACKLOG");
        if (m != null && m.recentDrop()) reasons.add("RECENT_DROPS");
        if (m != null && m.recentError()) reasons.add("RECENT_STORAGE_ERROR");
        if (m != null && m.slow()) reasons.add("HIGH_PROCESSING_LATENCY");
        add(out, "dataMayBeDelayed", !reasons.isEmpty());
        add(out, "delayReasons", reasons.isEmpty() ? "-" : String.join(",", reasons));
        return out.toString();
    }

    private static void add(StringJoiner out, String key, Object value) {
        out.add(key + "=" + (value == null ? "UNKNOWN" : value));
    }
}
