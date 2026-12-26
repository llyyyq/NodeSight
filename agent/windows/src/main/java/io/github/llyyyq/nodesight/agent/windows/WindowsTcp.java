package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.win32.StdCallLibrary;
import io.github.llyyyq.nodesight.agent.core.TcpSampler;

import java.util.function.BooleanSupplier;

import static io.github.llyyyq.nodesight.agent.core.TcpSampler.*;

public final class WindowsTcp {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int ESTABLISHED = 5;
    private static final int INSUFFICIENT_BUFFER = 122;

    private WindowsTcp() {}

    private interface IpHelper extends StdCallLibrary {
        IpHelper INSTANCE = Native.load("iphlpapi", IpHelper.class);

        int GetTcpTable(Memory data, Memory size, boolean sort);
        int GetTcp6Table(Memory data, Memory size, boolean sort);
    }

    interface Table {
        int query(Memory data, Memory size);
    }

    public static TcpSampler local() {
        return new TcpSampler(source());
    }

    static TcpSampler.Source source() {
        return (ipv6, expired) -> {
            if (expired.getAsBoolean()) {
                return Missing.TIMEOUT;
            }
            if (!Platform.isWindows()) {
                return Missing.UNSUPPORTED;
            }
            return read(ipv6, expired, (data, size) -> ipv6
                    ? IpHelper.INSTANCE.GetTcp6Table(data, size, false)
                    : IpHelper.INSTANCE.GetTcpTable(data, size, false));
        };
    }

    static Family read(boolean ipv6, BooleanSupplier expired, Table table) {
        int bytes = 16 * 1024;
        try (var size = new Memory(4)) {
            for (int attempt = 0; attempt < 3; attempt++) {
                if (expired.getAsBoolean()) {
                    return Missing.TIMEOUT;
                }
                try (var data = new Memory(bytes)) {
                    size.setInt(0, bytes);
                    data.clear();
                    data.setInt(0, -1);
                    try {
                        int status = table.query(data, size);
                        if (expired.getAsBoolean()) {
                            return Missing.TIMEOUT;
                        }
                        if (status == INSUFFICIENT_BUFFER) {
                            int required = size.getInt(0);
                            if (required <= bytes || required > MAX_BYTES) {
                                return Missing.LIMIT;
                            }
                            bytes = required;
                            continue;
                        }
                        return switch (status) {
                            case 0 -> count(data, size.getInt(0), ipv6, expired);
                            case 5 -> Missing.DENIED;
                            case 50, 120 -> Missing.UNSUPPORTED;
                            default -> Missing.READ_FAILED;
                        };
                    } finally {
                        data.clear();
                    }
                }
            }
        }
        return Missing.LIMIT;
    }

    private static Family count(Memory data, int size, boolean ipv6, BooleanSupplier expired) {
        // 基础表无 PID。MIB_TCPROW 与 MIB_TCP6ROW 首字段均为 DWORD 状态。
        int stride = ipv6 ? 52 : 20;
        long rows = Integer.toUnsignedLong(data.getInt(0));
        if (size > data.size() || 4 + rows * stride > size) {
            return Missing.INVALID_DATA;
        }
        long established = 0;
        for (int i = 0; i < rows; i++) {
            if ((i & 255) == 0 && expired.getAsBoolean()) {
                return Missing.TIMEOUT;
            }
            int state = data.getInt(4L + (long) i * stride);
            if (state < 1 || state > 12) {
                return Missing.INVALID_DATA;
            }
            if (state == ESTABLISHED) {
                established++;
            }
        }
        return new Value(established);
    }
}
