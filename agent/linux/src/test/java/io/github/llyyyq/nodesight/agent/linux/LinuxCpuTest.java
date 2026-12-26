package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.CpuSampler;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LinuxCpuTest {
    @Test
    void d01SkipsGuestsAndCountsIoWaitAsIdle() {
        var rows = new ArrayDeque<>(List.of("cpu  1 2 3 4 5 6 7 8 0 0", "cpu 3 3 4 8 9 7 8 10 2 1"));
        var sampler = new CpuSampler(() -> LinuxCpu.parse(rows.remove()));
        sampler.sample();
        assertEquals(new CpuSampler.Value(50), sampler.sample());
    }

    @Test
    void malformedOrPerCoreRowsAreNotHostSamples() {
        for (String row : List.of("", "cpu 1", "cpu0 1 2 3 4 5 6 7 8", "cpu 1 x 3 4 5 6 7 8")) {
            assertEquals(CpuSampler.Missing.READ_FAILED, new CpuSampler(() -> LinuxCpu.parse(row)).sample());
        }
    }

    @Test
    void decreasingIoWaitInvalidatesInterval() {
        var rows = new ArrayDeque<>(List.of("cpu 1 2 3 4 5 6 7 8", "cpu 9 2 3 8 4 6 7 8"));
        var sampler = new CpuSampler(() -> LinuxCpu.parse(rows.remove()));
        sampler.sample();
        assertEquals(CpuSampler.Missing.INVALID_INTERVAL, sampler.sample());
    }
}
