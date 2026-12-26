package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static io.github.llyyyq.nodesight.agent.core.DiskSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class WindowsDiskTest {
    @Test
    void d02ActualTotalAndCallerAvailableUseFullWidth() {
        try (var data = new Memory(96)) {
            data.clear();
            data.setLong(0, 1L << 32);
            data.setLong(8, 20);
            data.setLong(24, 10);
            data.setInt(88, 8);
            data.setInt(92, 512);
            assertEquals(new Value(1L << 44, 0), WindowsDisk.decode(data));
            data.setLong(32, 1);
            assertEquals(new Value(1L << 44, 4096), WindowsDisk.decode(data));
            data.setLong(0, Long.MAX_VALUE);
            assertThrows(ArithmeticException.class, () -> WindowsDisk.decode(data));
        }
    }

    @Test
    void d02RejectNonDriveTargets() {
        for (String invalid : new String[]{"", "C:", "C:\\folder", "\\\\example\\share\\"}) {
            assertTrue(WindowsDisk.select(invalid).sample() instanceof Missing);
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @EnabledIfSystemProperty(named = "nodesight.localDisk", matches = "true")
    void systemVolume() throws java.io.IOException {
        assertTrue(WindowsDisk.system().sample() instanceof Value);
        var target = WindowsDisk.bindSystem();
        assertTrue(WindowsDisk.reopen(target).sample() instanceof Value);
    }
}
