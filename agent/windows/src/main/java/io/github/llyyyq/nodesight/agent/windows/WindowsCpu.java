package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.ptr.LongByReference;
import com.sun.jna.win32.StdCallLibrary;
import io.github.llyyyq.nodesight.agent.core.CpuSampler;

import java.io.IOException;
import java.nio.file.AccessDeniedException;

public final class WindowsCpu implements CpuSampler.Source {
    private interface Kernel extends StdCallLibrary {
        Kernel INSTANCE = Native.load("kernel32", Kernel.class);

        short GetActiveProcessorGroupCount();

        boolean GetSystemTimes(LongByReference idle, LongByReference kernel, LongByReference user);
    }

    @Override
    public CpuSampler.Counters read() throws IOException {
        try {
            if (!Platform.isWindows()) {
                throw new UnsupportedOperationException();
            }
            requireSingleGroup(Kernel.INSTANCE.GetActiveProcessorGroupCount());
            var idle = new LongByReference();
            var kernel = new LongByReference();
            var user = new LongByReference();
            if (!Kernel.INSTANCE.GetSystemTimes(idle, kernel, user)) {
                throw failure(Native.getLastError());
            }
            return times(idle.getValue(), kernel.getValue(), user.getValue());
        } catch (LinkageError unavailable) {
            throw new UnsupportedOperationException(unavailable);
        }
    }

    static void requireSingleGroup(int groups) {
        if (groups != 1) {
            throw new UnsupportedOperationException("Whole-host CPU counters unavailable");
        }
    }

    static IOException failure(int error) {
        return error == 5 ? new AccessDeniedException("GetSystemTimes")
                : new IOException("GetSystemTimes failed with error " + error);
    }

    static CpuSampler.Counters times(long idle, long kernel, long user) {
        // Windows 的 kernel 包含 idle，保留独立的非空闲内核计数以检测回退。
        return new CpuSampler.Counters(1, idle, kernel >= idle ? kernel - idle : -1, user);
    }
}
