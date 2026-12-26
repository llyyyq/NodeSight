package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import io.github.llyyyq.nodesight.agent.core.NetworkSampler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.ToIntFunction;

import static io.github.llyyyq.nodesight.agent.core.NetworkSampler.*;

public final class WindowsNetwork {
    // MIB_IF_ROW2，按 Windows SDK 默认对齐。只访问目标、状态和两个累计字节字段。
    private static final int ROW_SIZE = 1352;
    private static final int INDEX = 8;
    private static final int GUID = 12;
    private static final int ALIAS = 28;
    private static final int ADDRESS_LENGTH = 1056;
    private static final int PERMANENT = 1092;
    private static final int FLAGS = 1152;
    private static final int TYPE = 1128;
    private static final int OPER_STATUS = 1156;
    private static final int IN_OCTETS = 1208;
    private static final int OUT_OCTETS = 1280;

    private WindowsNetwork() {}

    interface TableApi {
        int GetIfTable2(PointerByReference table);
        void FreeMibTable(Pointer table);
    }

    private interface IpHelper extends StdCallLibrary, TableApi {
        IpHelper INSTANCE = Native.load("iphlpapi", IpHelper.class);
        int GetIfEntry2(Memory row);
    }

    private record Local(int index, long luid, long guidLow, long guidHigh) implements Identity {
        @Override
        public String toString() { return "Local[private]"; }
    }

    public record Target(long luid, UUID guid, int type, String permanentAddress) implements Identity {
        public Target {
            if (luid == 0 || guid == null || guid.equals(new UUID(0, 0)) || type <= 0 || type == 24
                    || permanentAddress == null || !permanentAddress.matches("(?:[0-9a-f]{2}){0,32}")
                    || permanentAddress.matches("0+|f+")) {
                throw new IllegalArgumentException();
            }
        }

        @Override
        public String toString() { return "Target[private]"; }
    }

    private interface TableQuery<T> {
        T read(Pointer table) throws IOException;
    }

    private static TableApi systemTable() throws IOException {
        try {
            if (Platform.isWindows()) {
                return IpHelper.INSTANCE;
            }
        } catch (RuntimeException | LinkageError failure) {
            throw new IOException();
        }
        throw new IOException();
    }

    private static <T> T withTable(TableApi api, TableQuery<T> query) throws IOException {
        try {
            var out = new PointerByReference();
            if (api.GetIfTable2(out) != 0 || out.getValue() == null) {
                throw new IOException();
            }
            Pointer table = out.getValue();
            try {
                return query.read(table);
            } finally {
                api.FreeMibTable(table);
            }
        } catch (RuntimeException | LinkageError failure) {
            throw new IOException();
        }
    }

    public static Target bind(String name) throws IOException {
        if (name == null || name.isBlank()) {
            throw new IOException();
        }
        return withTable(systemTable(), table -> bind(name, table));
    }

    public static Map<String, Target> candidates() throws IOException {
        return candidates(systemTable());
    }

    static Map<String, Target> candidates(TableApi api) throws IOException {
        return withTable(api, table -> {
            int count = table.getInt(0);
            if (count < 0 || count > 65536) {
                throw new IOException();
            }
            var seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            var choices = new TreeMap<String, Target>(String.CASE_INSENSITIVE_ORDER);
            for (int i = 0; i < count; i++) {
                Pointer row = table.share(8L + (long) i * ROW_SIZE);
                String name = alias(row);
                // bind 按全表判重，即使另一行被过滤也不能选中同名接口。
                if (!seen.add(name)) {
                    choices.remove(name);
                } else if (displayable(name) && !excluded(row) && row.getInt(INDEX) > 0) {
                    try {
                        choices.put(name, target(row));
                    } catch (IllegalArgumentException invalid) {
                        // 身份不可靠，跳过本行。
                    }
                }
            }
            return Map.copyOf(choices);
        });
    }

    private static boolean displayable(String name) {
        if (name.codePoints().allMatch(ch -> Character.isWhitespace(ch) || Character.isSpaceChar(ch))) {
            return false;
        }
        return name.codePoints().noneMatch(ch -> switch (Character.getType(ch)) {
            case Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true;
            default -> ch == 0xfffd;
        });
    }

    private static String alias(Pointer row) throws IOException {
        int bytes = 0;
        while (bytes < 514 && row.getShort(ALIAS + bytes) != 0) {
            bytes += 2;
        }
        if (bytes == 514) {
            throw new IOException();
        }
        return new String(row.getByteArray(ALIAS, bytes), StandardCharsets.UTF_16LE);
    }

    static Target bind(String name, Pointer table) throws IOException {
        int count = table.getInt(0);
        if (count <= 0 || count > 65536 || name == null || name.isBlank()) {
            throw new IOException();
        }
        Target selected = null;
        for (int i = 0; i < count; i++) {
            // MIB_IF_TABLE2 的首行按 8 字节对齐，Alias 固定为 257 个 WCHAR。
            Pointer row = table.share(8L + (long) i * ROW_SIZE);
            if (!name.equalsIgnoreCase(alias(row))) {
                continue;
            }
            if (selected != null || excluded(row) || row.getInt(INDEX) <= 0) {
                throw new IOException();
            }
            try {
                selected = target(row);
            } catch (IllegalArgumentException invalid) {
                throw new IOException();
            }
        }
        if (selected == null) {
            throw new IOException();
        }
        return selected;
    }

    private static boolean excluded(Pointer row) {
        return row.getInt(TYPE) == 24 || (row.getByte(FLAGS) & 2) != 0;
    }

    private static Target target(Pointer row) {
        // GUID 前三段按 Windows 小端字段解释，最后八字节保留原序。
        long high = ((long) row.getInt(GUID) << 32) | (Short.toUnsignedLong(row.getShort(GUID + 4)) << 16)
                | Short.toUnsignedLong(row.getShort(GUID + 6));
        var guid = new UUID(high, Long.reverseBytes(row.getLong(GUID + 8)));
        int length = row.getInt(ADDRESS_LENGTH);
        if (length < 0 || length > 32) {
            throw new IllegalArgumentException();
        }
        String permanent = length == 0 ? "" : HexFormat.of().formatHex(row.getByteArray(PERMANENT, length));
        return new Target(row.getLong(0), guid, row.getInt(TYPE), permanent);
    }

    public static NetworkSampler reopen(Target target) {
        return reopen(target, WindowsNetwork::query);
    }

    static NetworkSampler reopen(Target target, ToIntFunction<Memory> query) {
        return NetworkSampler.reopen(target, () -> read(0, target, query));
    }

    public static NetworkSampler select(int index) {
        return new NetworkSampler(() -> read(index, WindowsNetwork::query));
    }

    private static int query(Memory row) {
        return Platform.isWindows() ? IpHelper.INSTANCE.GetIfEntry2(row) : 50;
    }

    static Reading read(int index, ToIntFunction<Memory> query) {
        return read(index, null, query);
    }

    private static Reading read(int index, Target expected, ToIntFunction<Memory> query) {
        if (expected == null && index <= 0) {
            return Reading.unavailable(Missing.INVALID_DATA);
        }
        try (var row = new Memory(ROW_SIZE)) {
            row.clear();
            if (expected == null) {
                row.setInt(INDEX, index);
            } else {
                row.setLong(0, expected.luid());
            }
            try {
                int status = query.applyAsInt(row);
                if (status != 0) {
                    return Reading.unavailable(switch (status) {
                        case 5 -> Missing.DENIED;
                        case 50, 120 -> Missing.UNSUPPORTED;
                        default -> Missing.READ_FAILED;
                    });
                }
                int actual = row.getInt(INDEX);
                if (actual <= 0 || expected == null && actual != index) {
                    return Reading.unavailable(Missing.TARGET_CHANGED);
                }
                if (excluded(row)) {
                    return Reading.unavailable(Missing.UNSUPPORTED);
                }
                var local = new Local(actual, row.getLong(0), row.getLong(GUID), row.getLong(GUID + 8));
                if (local.luid() == 0 || (local.guidLow() | local.guidHigh()) == 0) {
                    return Reading.unavailable(Missing.INVALID_DATA);
                }
                Identity identity = local;
                if (expected != null) {
                    if (!expected.equals(target(row))) {
                        return Reading.unavailable(Missing.TARGET_CHANGED);
                    }
                    identity = new Instance(expected, local);
                }
                if (row.getInt(OPER_STATUS) != 1) {
                    return new Reading(identity, Missing.DOWN, Missing.DOWN);
                }
                return new Reading(identity, new Octets(row.getLong(IN_OCTETS)), new Octets(row.getLong(OUT_OCTETS)));
            } finally {
                row.clear();
            }
        }
    }
}
