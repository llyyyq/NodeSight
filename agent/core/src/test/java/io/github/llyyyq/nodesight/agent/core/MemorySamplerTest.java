package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.AccessDeniedException;

import static io.github.llyyyq.nodesight.agent.core.MemorySampler.Missing.*;
import static io.github.llyyyq.nodesight.agent.core.MemorySampler.Value;
import static org.junit.jupiter.api.Assertions.*;

class MemorySamplerTest {
    @Test
    void d01ComputesFromBytesIncludingBothZeroBoundaries() {
        assertEquals(75, new Value(1L << 36, 1L << 34).usedPercent());
        assertEquals(100, new Value(Long.MAX_VALUE, 0).usedPercent());
        assertEquals(0, new Value(42, 42).usedPercent());
        assertTrue(new Value(Long.MAX_VALUE, Long.MAX_VALUE - 1).usedPercent() > 0);
    }

    @Test
    void d02RejectsImpossibleCounters() {
        assertThrows(IllegalArgumentException.class, () -> new Value(0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Value(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new Value(10, -1));
        assertThrows(IllegalArgumentException.class, () -> new Value(10, 11));
        assertThrows(IllegalArgumentException.class, () -> new MemorySampler.TotalOnly(0));
    }

    @Test
    void d02DistinguishesReadFailures() {
        assertEquals(DENIED, new MemorySampler(() -> { throw new AccessDeniedException("memory"); }).sample());
        assertEquals(DENIED, new MemorySampler(() -> { throw new SecurityException(); }).sample());
        assertEquals(UNSUPPORTED, new MemorySampler(() -> { throw new UnsupportedOperationException(); }).sample());
        assertEquals(READ_FAILED, new MemorySampler(() -> { throw new IOException(); }).sample());
    }
}
