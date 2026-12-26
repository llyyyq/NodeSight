package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.win32.StdCallLibrary;
import io.github.llyyyq.nodesight.agent.core.MemorySampler;

import java.util.function.ToIntFunction;

import static io.github.llyyyq.nodesight.agent.core.MemorySampler.Missing.*;

public final class WindowsMemory implements MemorySampler.Source {
    // MEMORYSTATUSEX 前两个 DWORD 之后依次是物理总量与可用量，均为 DWORDLONG。
    private static final int STATUS_BYTES = 64;
    private static final int TOTAL_PHYS_OFFSET = 8;
    private static final int AVAIL_PHYS_OFFSET = 16;

    private interface Kernel extends StdCallLibrary {
        Kernel INSTANCE = Native.load("kernel32", Kernel.class);

        boolean GlobalMemoryStatusEx(Memory status);
    }

    @Override
    public MemorySampler.Sample read() {
        try {
            if (!Platform.isWindows()) {
                return UNSUPPORTED;
            }
            return read(status -> {
                if (Kernel.INSTANCE.GlobalMemoryStatusEx(status)) {
                    return 0;
                }
                int error = Native.getLastError();
                return error == 0 ? -1 : error;
            });
        } catch (LinkageError unavailable) {
            return UNSUPPORTED;
        }
    }

    static MemorySampler.Sample read(ToIntFunction<Memory> query) {
        try (var status = new Memory(STATUS_BYTES)) {
            status.clear();
            status.setInt(0, STATUS_BYTES);
            return switch (query.applyAsInt(status)) {
                case 0 -> new MemorySampler.Value(status.getLong(TOTAL_PHYS_OFFSET), status.getLong(AVAIL_PHYS_OFFSET));
                case 5 -> DENIED;
                case 50, 120 -> UNSUPPORTED;
                default -> READ_FAILED;
            };
        } catch (IllegalArgumentException invalid) {
            return INVALID_DATA;
        }
    }
}
