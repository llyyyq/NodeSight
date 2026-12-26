package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.nio.file.AccessDeniedException;

public final class DiskSampler {
    public interface Source {
        String identity() throws IOException;

        /** 入口传已锁定身份，末检传本轮身份。允许来源在后续查询前识别冲突。 */
        default String identity(String expected) throws IOException {
            return identity();
        }

        Value capacity(String identity) throws IOException;
    }

    /** 来源在读取期间已明确观察到实例改变，区别于暂时无法读取。 */
    public static final class TargetChangedException extends IOException {}

    /** 当轮无法确认身份，保留此前锁定的实例。 */
    public static final class IdentityUnavailableException extends IOException {}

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
    private String selected;
    private Missing selectionFailure;
    private final boolean reopening;

    /** 只在启用时选择一次。首次身份不明时不能在后续轮次自动认领其他卷。 */
    public DiskSampler(Source source) {
        this(source, false);
    }

    /** 已绑定来源必须在 capacity 中验证持久身份。首次完整验证成功后才锁定本次实例。 */
    public static DiskSampler reopen(Source verified) {
        return new DiskSampler(verified, true);
    }

    private DiskSampler(Source source, boolean reopening) {
        this.source = source;
        this.reopening = reopening;
        if (reopening) {
            return;
        }
        String id = null;
        Missing failure = Missing.UNKNOWN_TARGET;
        try {
            id = source.identity();
        } catch (IOException | SecurityException | UnsupportedOperationException | LinkageError error) {
            failure = reason(error);
        }
        selected = id;
        selectionFailure = id == null || id.isBlank() ? failure : null;
    }

    public synchronized Sample sample() {
        if (selectionFailure != null) {
            return selectionFailure;
        }
        try {
            String current = source.identity(selected);
            if (current == null || current.isBlank()) {
                return unavailable();
            }
            if (selected != null && !selected.equals(current)) {
                return changed();
            }
            Value value = source.capacity(current);
            String after = source.identity(current);
            if (after == null || after.isBlank()) {
                return unavailable();
            }
            if (!current.equals(after)) {
                return changed();
            }
            if (value == null) {
                return Missing.READ_FAILED;
            }
            selected = current;
            return value;
        } catch (IdentityUnavailableException unavailable) {
            return unavailable();
        } catch (TargetChangedException changed) {
            return changed();
        } catch (IOException | SecurityException | UnsupportedOperationException | LinkageError error) {
            return reason(error);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return Missing.INVALID_DATA;
        }
    }

    private Missing unavailable() {
        return selected == null ? Missing.UNKNOWN_TARGET : Missing.TARGET_CHANGED;
    }

    private Missing changed() {
        if (reopening && selected != null) {
            selectionFailure = Missing.TARGET_CHANGED;
        }
        return Missing.TARGET_CHANGED;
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
