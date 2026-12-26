package io.github.llyyyq.nodesight.agent.core;

import java.util.ArrayDeque;
import java.util.List;
import java.nio.file.AccessDeniedException;

import io.github.llyyyq.nodesight.agent.core.CpuSampler.Counters;
import io.github.llyyyq.nodesight.agent.core.CpuSampler.Value;
import static io.github.llyyyq.nodesight.agent.core.CpuSampler.Missing.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CpuSamplerTest {
    @Test
    void d02IntervalsDistinguishZeroRollbackAndReconnect() {
        var data = new ArrayDeque<>(List.of(
                new Counters(1, 10, 10, 10), new Counters(1, 20, 10, 10),
                new Counters(1, 20, 10, 10), new Counters(1, 21, 9, 40),
                new Counters(1, 21, 10, 40), new Counters(1, 24, 11, 40)));
        var sampler = new CpuSampler(data::remove);
        assertEquals(BASELINE, sampler.sample());
        assertEquals(new Value(0), sampler.sample());
        assertEquals(INVALID_INTERVAL, sampler.sample());
        assertEquals(INVALID_INTERVAL, sampler.sample());
        assertEquals(new Value(100), sampler.sample());
        sampler.reset();
        assertEquals(BASELINE, sampler.sample());
    }

    @Test
    void deniedIsNotZero() {
        assertEquals(DENIED, new CpuSampler(() -> { throw new AccessDeniedException("cpu"); }).sample());
    }

    @Test
    void readFailureBreaksContinuity() {
        int[] calls = {0};
        var sampler = new CpuSampler(() -> switch (++calls[0]) {
            case 1 -> new Counters(1, 1, 1);
            case 2 -> throw new java.io.IOException();
            default -> new Counters(1, 2, 2);
        });
        assertEquals(BASELINE, sampler.sample());
        assertEquals(READ_FAILED, sampler.sample());
        assertEquals(BASELINE, sampler.sample());
    }

    @Test
    void wideCountersKeepSmallDeltas() {
        long end = Long.MAX_VALUE;
        var rows = new ArrayDeque<>(List.of(new Counters(1, end - 3, end - 1), new Counters(1, end, end)));
        var sampler = new CpuSampler(rows::remove);
        sampler.sample();
        assertEquals(new Value(25), sampler.sample());
    }
}
