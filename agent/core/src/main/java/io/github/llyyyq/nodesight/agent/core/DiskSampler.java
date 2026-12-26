package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.nio.file.AccessDeniedException;

public final class DiskSampler {
    public interface Source {
        String identity() throws IOException;
        Value capacity(String identity) throws IOException;
    }

    public sealed interface Sample permits Value, Missing {}

    public record Value(long totalBytes, long availableBytes) implements Sample {
        public Value {
            if (totalBytes <= 0 || availableBytes < 0 || availableBytes > totalBytes) {
                throw new IllegalArgumentException();
            }
        }
    }

    public enum Missing implements Sample {
        DENIED, UNSUPPORTED, UNKNOWN_TARGET, TARGET_CHANGED, INVALID_DATA, READ_FAILED
    }

    private final Source source;
    private final String selected;
    private final Missing selectionFailure;

    /** 只在启用时选择一次。首次身份不明时不能在后续轮次自动认领其他卷。 */
    public DiskSampler(Source source) {
        this.source = source;
        String id = null;
        Missing failure = Missing.UNKNOWN_TARGET;
        try {
            id = source.identity();
        } catch (IOException | SecurityException | UnsupportedOperationException | LinkageError error) {
            failure = reason(error);
        }
        selected = id;
        selectionFailure = failure;
    }

    public Sample sample() {
        if (selected == null || selected.isBlank()) {
            return selectionFailure;
        }
        try {
            if (!selected.equals(source.identity())) {
                return Missing.TARGET_CHANGED;
            }
            Value value = source.capacity(selected);
            if (!selected.equals(source.identity())) {
                return Missing.TARGET_CHANGED;
            }
            return value == null ? Missing.READ_FAILED : value;
        } catch (IOException | SecurityException | UnsupportedOperationException | LinkageError error) {
            return reason(error);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return Missing.INVALID_DATA;
        }
    }

    private static Missing reason(Throwable error) {
        return switch (error) {
            case AccessDeniedException denied -> Missing.DENIED;
            case SecurityException denied -> Missing.DENIED;
            case UnsupportedOperationException unsupported -> Missing.UNSUPPORTED;
            case LinkageError unavailable -> Missing.UNSUPPORTED;
            default -> Missing.READ_FAILED;
        };
    }
}
