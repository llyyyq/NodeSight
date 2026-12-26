package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.MemorySampler;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static io.github.llyyyq.nodesight.agent.core.MemorySampler.Missing.INVALID_DATA;

public final class LinuxMemory implements MemorySampler.Source {
    private static final Pattern FIELD = Pattern.compile("(MemTotal|MemAvailable):\\s+([0-9]+)\\s+kB");

    @Override
    public MemorySampler.Sample read() throws IOException {
        if (!"Linux".equals(System.getProperty("os.name"))) {
            throw new UnsupportedOperationException();
        }
        try (var reader = Files.newBufferedReader(Path.of("/proc/meminfo"))) {
            return parse(reader);
        } catch (NoSuchFileException missing) {
            throw new UnsupportedOperationException(missing);
        }
    }

    static MemorySampler.Sample parse(BufferedReader reader) throws IOException {
        Long total = null;
        Long available = null;
        try {
            // 读到末尾以发现重复字段。procfs 的 kB 对应 1024 字节。
            for (String row; (row = reader.readLine()) != null; ) {
                row = row.strip();
                if (!row.startsWith("MemTotal:") && !row.startsWith("MemAvailable:")) {
                    continue;
                }
                var field = FIELD.matcher(row);
                if (!field.matches()) {
                    return INVALID_DATA;
                }
                long bytes = Math.multiplyExact(Long.parseLong(field.group(2)), 1024L);
                if (field.group(1).equals("MemTotal")) {
                    if (total != null) {
                        return INVALID_DATA;
                    }
                    total = bytes;
                } else {
                    if (available != null) {
                        return INVALID_DATA;
                    }
                    available = bytes;
                }
            }
            if (total == null) {
                return INVALID_DATA;
            }
            return available == null ? new MemorySampler.TotalOnly(total) : new MemorySampler.Value(total, available);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return INVALID_DATA;
        }
    }
}
