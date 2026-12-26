package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

public final class TcpSampler {
    public interface Source {
        Family read(boolean ipv6, BooleanSupplier expired) throws IOException;
    }

    public sealed interface Family permits Sample, Disabled {}
    public enum Disabled implements Family { CONFIRMED }
    public sealed interface Sample extends Family permits Value, Missing {}
    public record Value(long established) implements Sample {
        public Value {
            if (established < 0) {
                throw new IllegalArgumentException();
            }
        }
    }
    public enum Missing implements Sample { DENIED, UNSUPPORTED, READ_FAILED, INVALID_DATA, TIMEOUT, LIMIT }

    private static final long BUDGET = TimeUnit.MILLISECONDS.toNanos(1500);
    private final Source source;
    private final LongSupplier clock;

    public TcpSampler(Source source) {
        this(source, System::nanoTime);
    }

    TcpSampler(Source source, LongSupplier clock) {
        this.source = source;
        this.clock = clock;
    }

    public Sample sample() {
        long start = clock.getAsLong();
        BooleanSupplier expired = () -> Thread.currentThread().isInterrupted() || clock.getAsLong() - start >= BUDGET;
        try {
            long count = 0;
            boolean observed = false;
            for (boolean ipv6 : new boolean[]{false, true}) {
                if (expired.getAsBoolean()) {
                    return Missing.TIMEOUT;
                }
                var family = source.read(ipv6, expired);
                if (expired.getAsBoolean()) {
                    return Missing.TIMEOUT;
                }
                switch (family) {
                    case Value value -> {
                        observed = true;
                        count = Math.addExact(count, value.established());
                    }
                    case Missing missing -> { return missing; }
                    case Disabled disabled -> { }
                    case null -> { return Missing.INVALID_DATA; }
                }
            }
            return observed ? new Value(count) : Missing.UNSUPPORTED;
        } catch (AccessDeniedException | SecurityException denied) {
            return Missing.DENIED;
        } catch (UnsupportedOperationException | LinkageError unsupported) {
            return Missing.UNSUPPORTED;
        } catch (ArithmeticException | IllegalArgumentException invalid) {
            return Missing.INVALID_DATA;
        } catch (IOException failed) {
            return Missing.READ_FAILED;
        }
    }
}
