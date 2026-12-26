package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.nio.file.AccessDeniedException;

public final class MemorySampler {
    public interface Source {
        Sample read() throws IOException;
    }

    public sealed interface Sample permits Value, TotalOnly, Missing {}

    public record Value(long totalBytes, long availableBytes) implements Sample {
        public Value {
            if (totalBytes <= 0 || availableBytes < 0 || availableBytes > totalBytes) {
                throw new IllegalArgumentException("Invalid physical memory counters");
            }
        }

        public double usedPercent() {
            return (totalBytes - availableBytes) / (double) totalBytes * 100;
        }
    }

    /** 平台未提供可用量，保留总量，不推算使用率。 */
    public record TotalOnly(long totalBytes) implements Sample {
        public TotalOnly {
            if (totalBytes <= 0) {
                throw new IllegalArgumentException("Invalid physical memory total");
            }
        }
    }

    public enum Missing implements Sample {
        INVALID_DATA, DENIED, UNSUPPORTED, READ_FAILED
    }

    private final Source source;

    public MemorySampler(Source source) {
        this.source = source;
    }

    public Sample sample() {
        try {
            return source.read();
        } catch (AccessDeniedException | SecurityException denied) {
            return Missing.DENIED;
        } catch (UnsupportedOperationException unsupported) {
            return Missing.UNSUPPORTED;
        } catch (IOException failure) {
            return Missing.READ_FAILED;
        }
    }
}
