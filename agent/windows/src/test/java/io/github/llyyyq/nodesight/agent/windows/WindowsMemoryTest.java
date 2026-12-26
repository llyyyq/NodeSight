package io.github.llyyyq.nodesight.agent.windows;

import io.github.llyyyq.nodesight.agent.core.MemorySampler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.*;

class WindowsMemoryTest {
    @Test
    void d01UsesPhysicalFieldsAtFullWidth() {
        var sample = WindowsMemory.read(status -> {
            assertEquals(64, status.getInt(0));
            status.setInt(4, 99);
            status.setLong(8, 1L << 36);
            status.setLong(16, 1L << 34);
            status.setLong(24, 123);
            return 0;
        });
        assertEquals(new MemorySampler.Value(1L << 36, 1L << 34), sample);
    }

    @Test
    void d02RejectsInvalidNativeResults() {
        assertEquals(MemorySampler.Missing.DENIED, WindowsMemory.read(status -> 5));
        assertEquals(MemorySampler.Missing.READ_FAILED, WindowsMemory.read(status -> 87));
        assertEquals(MemorySampler.Missing.UNSUPPORTED, WindowsMemory.read(status -> 120));
        assertEquals(MemorySampler.Missing.INVALID_DATA, WindowsMemory.read(status -> {
            status.setLong(8, 1);
            status.setLong(16, Long.MIN_VALUE);
            return 0;
        }));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @EnabledIfSystemProperty(named = "nodesight.localMemory", matches = "true")
    void readsLocalPhysicalMemoryWithoutReportingValues() {
        var sample = new MemorySampler(new WindowsMemory()).sample();
        assertTrue(sample instanceof MemorySampler.Value);
        double percent = ((MemorySampler.Value) sample).usedPercent();
        assertTrue(percent >= 0 && percent <= 100);
    }
}
