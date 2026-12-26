package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.time.Duration;

public final class CpuSampler {
    public static final Duration DEFAULT_PERIOD = Duration.ofSeconds(5);

    public interface Source {
        Counters read() throws IOException;
    }

    /** 同一单位的累积计数，前 idleFields 项为空闲，其余为忙碌。 */
    public record Counters(int idleFields, long... ticks) {
        public Counters {
            ticks = ticks.clone();
        }

        @Override
        public long[] ticks() {
            return ticks.clone();
        }
    }

    public sealed interface Sample permits Value, Missing {}

    public record Value(double percent) implements Sample {}

    public enum Missing implements Sample {
        BASELINE, INVALID_INTERVAL, DENIED, UNSUPPORTED, READ_FAILED
    }

    private final Source source;
    private Counters previous;

    public CpuSampler(Source source) {
        this.source = source;
    }

    public synchronized void reset() {
        previous = null;
    }

    public synchronized Sample sample() {
        Counters last = previous;
        previous = null;
        Counters now;
        try {
            now = source.read();
        } catch (AccessDeniedException | SecurityException denied) {
            return Missing.DENIED;
        } catch (UnsupportedOperationException unsupported) {
            return Missing.UNSUPPORTED;
        } catch (IOException failure) {
            return Missing.READ_FAILED;
        }
        if (now.idleFields < 1 || now.idleFields >= now.ticks.length) {
            return Missing.INVALID_INTERVAL;
        }
        for (long tick : now.ticks) {
            if (tick < 0) {
                return Missing.INVALID_INTERVAL;
            }
        }
        previous = now;
        if (last == null) {
            return Missing.BASELINE;
        }
        if (last.idleFields != now.idleFields || last.ticks.length != now.ticks.length) {
            return Missing.INVALID_INTERVAL;
        }
        double idle = 0;
        double busy = 0;
        for (int i = 0; i < now.ticks.length; i++) {
            long delta = now.ticks[i] - last.ticks[i];
            if (delta < 0) {
                return Missing.INVALID_INTERVAL;
            }
            if (i < now.idleFields) {
                idle += delta;
            } else {
                busy += delta;
            }
        }
        double total = idle + busy;
        return total == 0 ? Missing.INVALID_INTERVAL : new Value(busy / total * 100);
    }
}
