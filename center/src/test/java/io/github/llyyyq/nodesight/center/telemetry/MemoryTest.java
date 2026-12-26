package io.github.llyyyq.nodesight.center.telemetry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MemoryTest {
    @Test
    void d01FullMemoryIsExactlyOneHundredForBothRoundingDirections() {
        assertAll(
                () -> assertEquals(100.0, new Memory(1_500_000_000_000_003L, 0L, null).usedPercent()),
                () -> assertEquals(100.0, new Memory(1_500_000_000_000_005L, 0L, null).usedPercent()));
    }

    @Test
    void d01SubtractsBytesBeforeConvertingToDoubleAndLeavesMissingValuesAbsent() {
        assertEquals(0.0, new Memory(Long.MAX_VALUE, Long.MAX_VALUE, null).usedPercent());
        assertEquals(1.0 / Long.MAX_VALUE * 100, new Memory(Long.MAX_VALUE, Long.MAX_VALUE - 1, null).usedPercent());
        assertEquals(12.5, new Memory(8L, 7L, null).usedPercent());
        assertNull(new Memory(8L, null, Memory.Missing.UNAVAILABLE).usedPercent());
        assertNull(new Memory(null, null, Memory.Missing.PERMISSION_DENIED).usedPercent());
        assertNull(Memory.NONE.usedPercent());
    }
}
