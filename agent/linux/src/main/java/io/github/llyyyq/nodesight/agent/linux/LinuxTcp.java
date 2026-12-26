package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.TcpSampler;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

import static io.github.llyyyq.nodesight.agent.core.TcpSampler.*;

public final class LinuxTcp {
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_LINE = 4096;

    private LinuxTcp() {}

    interface Flag {
        String read() throws IOException;
    }

    public static TcpSampler local() {
        return new TcpSampler((ipv6, expired) -> {
            Path table = Path.of(ipv6 ? "/proc/net/tcp6" : "/proc/net/tcp");
            try (var stream = Files.newInputStream(table)) {
                return scan(stream, ipv6, expired);
            } catch (NoSuchFileException absent) {
                if (!ipv6) {
                    return Missing.READ_FAILED;
                }
                return absent(() -> {
                    try (var flag = Files.newInputStream(Path.of("/sys/module/ipv6/parameters/disable"))) {
                        byte[] value = flag.readNBytes(8);
                        return value.length == 8 ? "" : new String(value, java.nio.charset.StandardCharsets.US_ASCII).strip();
                    }
                });
            }
        });
    }

    static Family absent(Flag flag) throws IOException {
        try {
            return switch (flag.read()) {
                case "1", "Y" -> Disabled.CONFIRMED;
                default -> Missing.READ_FAILED;
            };
        } catch (NoSuchFileException unknown) {
            return Missing.READ_FAILED;
        }
    }

    static Family scan(InputStream stream, boolean ipv6, BooleanSupplier expired) throws IOException {
        byte[] buffer = new byte[8192];
        var row = new Row(ipv6 ? 32 : 8);
        int bytes = 0;
        try {
            while (!expired.getAsBoolean()) {
                int n = stream.read(buffer);
                if (n == -1) {
                    return row.header || row.length != 0 ? Missing.INVALID_DATA : new Value(row.count);
                }
                if ((bytes += n) > MAX_BYTES) {
                    return Missing.LIMIT;
                }
                for (int i = 0; i < n; i++) {
                    if (!row.accept(buffer[i])) {
                        return Missing.INVALID_DATA;
                    }
                }
            }
            return Missing.TIMEOUT;
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    /** 逐行核对列边界。除了状态码，只保留长度和计数，不构造端点字符串。 */
    private static final class Row {
        private static final String[] COLUMNS = {"sl", "local_address", "rem_address", "st", "tx_queue",
                "rx_queue", "tr", "tm->when", "retrnsmt", "uid", "timeout", "inode"};
        private final int digits;
        private boolean header = true;
        private int length;
        private int field;
        private int width;
        private int state;
        private int count;
        private boolean colon;

        Row(int digits) {
            this.digits = digits;
        }

        boolean accept(int c) {
            if (++length > MAX_LINE) {
                return false;
            }
            if (c == ' ' || c == '\t' || c == '\n') {
                if (width != 0) {
                    if (!complete()) {
                        return false;
                    }
                    field++;
                    width = 0;
                    colon = false;
                }
                if (c == '\n') {
                    if (header ? field != COLUMNS.length : field < 10) {
                        return false;
                    }
                    if (!header && state == 1) {
                        count++;
                    }
                    header = false;
                    length = field = state = 0;
                }
                return true;
            }
            if (c < 33 || c > 126) {
                return false;
            }
            int index = width++;
            if (header) {
                if (field >= COLUMNS.length) {
                    return false;
                }
                String label = label();
                return index < label.length() && label.charAt(index) == c;
            }
            return switch (field) {
                case 0 -> {
                    if (c == ':' && index > 0 && !colon) {
                        colon = true;
                        yield true;
                    }
                    yield !colon && c >= '0' && c <= '9';
                }
                case 1, 2 -> index == digits ? c == ':' : Character.digit(c, 16) >= 0;
                case 3 -> {
                    int value = Character.digit(c, 16);
                    state = 16 * state + value;
                    yield index < 2 && value >= 0;
                }
                default -> true;
            };
        }

        private String label() {
            return field == 2 && digits == 32 ? "remote_address" : COLUMNS[field];
        }

        private boolean complete() {
            if (header) {
                return width == label().length();
            }
            return switch (field) {
                case 0 -> colon;
                case 1, 2 -> width == digits + 5;
                case 3 -> width == 2 && state >= 1 && state <= 12;
                default -> true;
            };
        }
    }
}
