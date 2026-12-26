package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.CpuSampler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

public final class LinuxCpu implements CpuSampler.Source {
    @Override
    public CpuSampler.Counters read() throws IOException {
        if (!"Linux".equals(System.getProperty("os.name"))) {
            throw new UnsupportedOperationException();
        }
        try (var reader = Files.newBufferedReader(Path.of("/proc/stat"))) {
            return parse(reader.readLine());
        } catch (NoSuchFileException missing) {
            throw new UnsupportedOperationException(missing);
        }
    }

    static CpuSampler.Counters parse(String row) throws IOException {
        String[] fields = row == null ? new String[0] : row.strip().split("\\s+");
        if (fields.length < 9 || !"cpu".equals(fields[0])) {
            throw new IOException("Incomplete aggregate CPU counters");
        }
        // guest 和 guest_nice 已计入 user 和 nice。只读取到 steal。
        try {
            return new CpuSampler.Counters(2, Long.parseLong(fields[4]), Long.parseLong(fields[5]),
                    Long.parseLong(fields[1]), Long.parseLong(fields[2]), Long.parseLong(fields[3]),
                    Long.parseLong(fields[6]), Long.parseLong(fields[7]), Long.parseLong(fields[8]));
        } catch (NumberFormatException invalid) {
            throw new IOException("Invalid CPU counter", invalid);
        }
    }
}
