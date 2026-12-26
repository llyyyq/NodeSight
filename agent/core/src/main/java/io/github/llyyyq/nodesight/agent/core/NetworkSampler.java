package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.util.function.LongSupplier;

public final class NetworkSampler {
    public interface Source {
        Reading read() throws IOException;
    }

    /** 仅在本次选择的生命周期内比较，不随速率结果暴露。 */
    public interface Identity {
        default Identity persistent() { return this; }
    }

    /** 持久目标决定是否可采，本次实例决定能否沿用上轮计数。 */
    public record Instance(Identity persistent, Identity local) implements Identity {
        public Instance {
            java.util.Objects.requireNonNull(persistent);
            java.util.Objects.requireNonNull(local);
        }

        @Override
        public String toString() { return "Instance[local]"; }
    }

    public sealed interface Rate permits Missing, Value {}
    public sealed interface Counter permits Missing, Octets {}

    public enum Missing implements Rate, Counter {
        BASELINE, RESET, INVALID_INTERVAL, INVALID_DATA, DENIED, UNSUPPORTED, READ_FAILED, TARGET_CHANGED, DOWN
    }

    public record Value(double bytesPerSec) implements Rate {
        public Value {
            if (!Double.isFinite(bytesPerSec) || bytesPerSec < 0) {
                throw new IllegalArgumentException();
            }
        }
    }

    /** 保存无符号 64 位累计字节的原始位，不把最高位当成符号。 */
    public record Octets(long bits) implements Counter {}

    public record Reading(Identity identity, Counter rx, Counter tx) {
        public static Reading unavailable(Missing reason) {
            return new Reading(null, reason, reason);
        }

        @Override
        public String toString() {
            return "Reading[local]";
        }
    }

    public record Sample(Rate networkRxBytesPerSec, Rate networkTxBytesPerSec) {}

    private final Source source;
    private final LongSupplier clock;
    private final Identity selected;
    private final Missing selectionFailure;
    private Reading previous;
    private long previousNanos;

    /** 构造时只认领目标；第一次 sample 才建立计数基准。 */
    public NetworkSampler(Source source) {
        this(source, System::nanoTime);
    }

    NetworkSampler(Source source, LongSupplier clock) {
        this.source = source;
        this.clock = clock;
        var initial = read();
        selected = initial.identity();
        selectionFailure = initial.rx() instanceof Missing reason ? reason : Missing.INVALID_DATA;
    }

    /** 不在重开时试读，失联后仍以原始记录为准。 */
    public static NetworkSampler reopen(Identity target, Source source) {
        return new NetworkSampler(target, source);
    }

    private NetworkSampler(Identity target, Source source) {
        selected = java.util.Objects.requireNonNull(target);
        this.source = source;
        clock = System::nanoTime;
        selectionFailure = null;
    }

    public void reset() {
        previous = null;
    }

    public Sample sample() {
        if (selected == null) {
            return missing(selectionFailure);
        }
        var current = read();
        if (current.identity() == null) {
            return missing(current.rx() instanceof Missing reason ? reason : Missing.INVALID_DATA);
        }
        if (!selected.equals(current.identity().persistent())) {
            return missing(Missing.TARGET_CHANGED);
        }
        if (previous != null && !previous.identity().equals(current.identity())) {
            reset();
        }
        long now = clock.getAsLong();
        long elapsed = now - previousNanos;
        if (previous != null && elapsed <= 0) {
            return missing(Missing.INVALID_INTERVAL);
        }
        var last = previous;
        previous = current;
        previousNanos = now;
        return new Sample(rate(last == null ? null : last.rx(), current.rx(), elapsed),
                rate(last == null ? null : last.tx(), current.tx(), elapsed));
    }

    private Sample missing(Missing reason) {
        reset();
        return new Sample(reason, reason);
    }

    private Reading read() {
        try {
            var reading = source.read();
            return reading == null ? Reading.unavailable(Missing.INVALID_DATA) : reading;
        } catch (AccessDeniedException | SecurityException denied) {
            return Reading.unavailable(Missing.DENIED);
        } catch (UnsupportedOperationException | LinkageError unsupported) {
            return Reading.unavailable(Missing.UNSUPPORTED);
        } catch (IOException | RuntimeException failure) {
            return Reading.unavailable(Missing.READ_FAILED);
        }
    }

    private static Rate rate(Counter previous, Counter current, long nanos) {
        if (current instanceof Missing missing) {
            return missing;
        }
        if (!(current instanceof Octets now)) {
            return Missing.INVALID_DATA;
        }
        if (!(previous instanceof Octets last)) {
            return Missing.BASELINE;
        }
        if (Long.compareUnsigned(now.bits(), last.bits()) < 0) {
            return Missing.RESET;
        }
        // 先作整数差，再转成浮点数，保留大计数上的微小增量。
        long delta = now.bits() - last.bits();
        double bytes = delta >= 0 ? delta : (delta & Long.MAX_VALUE) + 0x1.0p63;
        return new Value(bytes * 1_000_000_000.0 / nanos);
    }
}
