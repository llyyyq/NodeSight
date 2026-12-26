package io.github.llyyyq.nodesight.center.device;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.function.LongSupplier;

import static java.util.concurrent.TimeUnit.SECONDS;

/** 进程内指标健康。延迟按完成时刻入窗，所有阈值均在换算为毫秒之前判断。 */
public record MetricHealth(int pending, int maxPending, Instant committedAt, long dropped, long errors,
                           boolean recentDrop, boolean recentError, int count, boolean truncated,
                           double averageNanos, long p95Nanos, long maxNanos) {
    public boolean backlog() {
        return pending >= 8 || maxPending >= 4;
    }

    public boolean slow() {
        return p95Nanos >= SECONDS.toNanos(1) || maxNanos >= SECONDS.toNanos(3);
    }

    static final class Window {
        private static final int CAPACITY = 1024;
        private final long[] completed = new long[CAPACITY];
        private final long[] elapsed = new long[CAPACITY];
        private final LongSupplier nanos;
        private final Clock utc;
        private int size;
        private int next;
        private Long overwritten;
        private Long lastDrop;
        private Long lastError;
        private long drops;
        private long errors;
        private Instant committed;

        Window(LongSupplier nanos, Clock utc) {
            this.nanos = nanos;
            this.utc = utc;
        }

        synchronized void drop() {
            drops++;
            lastDrop = time();
        }

        synchronized void finish(DeviceAccess.MetricResult result, long received) {
            switch (result) {
                case STORAGE_ERROR -> {
                    errors++;
                    lastError = time();
                }
                case ACCEPTED, DUPLICATE, CONFLICT, STALE_EXPIRED -> {
                    Long end = time();
                    if (result == DeviceAccess.MetricResult.ACCEPTED) {
                        try {
                            committed = utc.instant();
                        } catch (RuntimeException unavailable) {
                            committed = null;
                        }
                    }
                    if (end == null || end - received < 0) {
                        return;
                    }
                    if (size == CAPACITY) {
                        // 完成时刻有序，只需跟踪最后被覆盖的点。
                        overwritten = completed[next];
                    } else {
                        size++;
                    }
                    completed[next] = end;
                    elapsed[next] = end - received;
                    next = (next + 1) % CAPACITY;
                }
                default -> { }
            }
        }

        private Long time() {
            try {
                return nanos.getAsLong();
            } catch (RuntimeException unavailable) {
                return null;
            }
        }

        private static boolean recent(Long at, long now) {
            return at != null && now - at >= 0 && now - at < SECONDS.toNanos(60);
        }

        MetricHealth snapshot(int pending, int maxPending) {
            long[] values;
            int count = 0;
            boolean truncated, recentDrop, recentError;
            long dropped, failures;
            Instant committedAt;
            synchronized (this) {
                long now = nanos.getAsLong();
                values = new long[size];
                for (int i = 0; i < size; i++) {
                    long age = now - completed[i];
                    if (age >= 0 && age < SECONDS.toNanos(60)) {
                        values[count++] = elapsed[i];
                    }
                }
                truncated = recent(overwritten, now);
                recentDrop = recent(lastDrop, now);
                recentError = recent(lastError, now);
                dropped = drops;
                failures = errors;
                committedAt = committed;
            }
            Arrays.sort(values, 0, count);
            double avg = 0;
            for (int i = 0; i < count; i++) {
                avg += values[i];
            }
            return new MetricHealth(pending, maxPending, committedAt, dropped, failures, recentDrop, recentError,
                    count, truncated, count == 0 ? 0 : avg / count,
                    count == 0 ? 0 : values[(95 * count - 1) / 100], count == 0 ? 0 : values[count - 1]);
        }
    }
}
