package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.win32.StdCallLibrary;
import io.github.llyyyq.nodesight.agent.core.NetworkSampler;

import java.util.function.ToIntFunction;

import static io.github.llyyyq.nodesight.agent.core.NetworkSampler.*;

public final class WindowsNetwork {
    // MIB_IF_ROW2，按 Windows SDK 默认对齐。只访问目标、状态和两个累计字节字段。
    private static final int ROW_SIZE = 1352;
    private static final int INDEX = 8;
    private static final int GUID = 12;
    private static final int TYPE = 1128;
    private static final int OPER_STATUS = 1156;
    private static final int IN_OCTETS = 1208;
    private static final int OUT_OCTETS = 1280;

    private WindowsNetwork() {}

    private interface IpHelper extends StdCallLibrary {
        IpHelper INSTANCE = Native.load("iphlpapi", IpHelper.class);
        int GetIfEntry2(Memory row);
    }

    private record Target(int index, long luid, long guidLow, long guidHigh) implements Identity {}

    public static NetworkSampler select(int index) {
        return new NetworkSampler(() -> {
            if (!Platform.isWindows()) {
                return Reading.unavailable(Missing.UNSUPPORTED);
            }
            return read(index, row -> IpHelper.INSTANCE.GetIfEntry2(row));
        });
    }

    static Reading read(int index, ToIntFunction<Memory> query) {
        if (index <= 0) {
            return Reading.unavailable(Missing.INVALID_DATA);
        }
        try (var row = new Memory(ROW_SIZE)) {
            row.clear();
            row.setInt(INDEX, index);
            try {
                int status = query.applyAsInt(row);
                if (status != 0) {
                    return Reading.unavailable(switch (status) {
                        case 5 -> Missing.DENIED;
                        case 50, 120 -> Missing.UNSUPPORTED;
                        default -> Missing.READ_FAILED;
                    });
                }
                if (row.getInt(INDEX) != index) {
                    return Reading.unavailable(Missing.TARGET_CHANGED);
                }
                if (row.getInt(TYPE) == 24) { // IF_TYPE_SOFTWARE_LOOPBACK
                    return Reading.unavailable(Missing.UNSUPPORTED);
                }
                long luid = row.getLong(0);
                long low = row.getLong(GUID);
                long high = row.getLong(GUID + 8);
                if (luid == 0 || (low | high) == 0) {
                    return Reading.unavailable(Missing.INVALID_DATA);
                }
                var target = new Target(index, luid, low, high);
                if (row.getInt(OPER_STATUS) != 1) {
                    return new Reading(target, Missing.DOWN, Missing.DOWN);
                }
                return new Reading(target, new Octets(row.getLong(IN_OCTETS)), new Octets(row.getLong(OUT_OCTETS)));
            } finally {
                row.clear();
            }
        }
    }
}
