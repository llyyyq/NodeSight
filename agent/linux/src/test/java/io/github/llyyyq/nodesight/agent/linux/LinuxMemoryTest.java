package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.MemorySampler;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LinuxMemoryTest {
    private MemorySampler.Sample parse(String text) throws IOException {
        try (var reader = new BufferedReader(new StringReader(text))) {
            return LinuxMemory.parse(reader);
        }
    }

    @Test
    void d01UsesAvailableInKiBRegardlessOfOrder() throws Exception {
        assertEquals(new MemorySampler.Value(1L << 35, 1L << 33),
                parse("MemAvailable:\t8388608 kB\nMemFree: 5 kB\nMemTotal:   33554432 kB\n"));
        assertEquals(new MemorySampler.Value(1024, 0), parse("MemTotal: 1 kB\nMemAvailable: 0 kB"));
    }

    @Test
    void d02NeverSubstitutesFreeForAvailable() throws Exception {
        assertEquals(new MemorySampler.TotalOnly(8192), parse("MemTotal: 8 kB\nMemFree: 7 kB"));
    }

    @Test
    void d02RejectsAmbiguousMalformedAndOverflowingFields() throws Exception {
        String total = "MemTotal: 8 kB\n";
        for (String row : List.of("MemTotal: 8 kB", "MemAvailable: 1 kB\nMemAvailable: 1 kB",
                "MemAvailable: 1 MB", "MemAvailable: 1", "MemAvailable: -1 kB", "MemAvailable: 9 kB",
                "MemAvailable: 9007199254740992 kB", "MemAvailable: 9223372036854775808 kB")) {
            assertEquals(MemorySampler.Missing.INVALID_DATA, parse(total + row));
        }
        for (String row : List.of("", "MemFree: 3 kB", "MemTotal: 0 kB", "MemTotal: 9007199254740992 kB")) {
            assertEquals(MemorySampler.Missing.INVALID_DATA, parse(row));
        }
    }
}
