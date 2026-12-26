package io.github.llyyyq.nodesight.agent.windows;

import io.github.llyyyq.nodesight.agent.core.CpuSampler;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WindowsCpuTest {
    @Test
    void d01KernelAlreadyIncludesIdle() {
        var rows = new ArrayDeque<>(List.of(WindowsCpu.times(10, 20, 30), WindowsCpu.times(16, 28, 32)));
        var sampler = new CpuSampler(rows::remove);
        sampler.sample();
        assertEquals(new CpuSampler.Value(40), sampler.sample());
    }

    @Test
    void groupAndErrorStatesAreDistinct() {
        assertEquals(CpuSampler.Missing.UNSUPPORTED, new CpuSampler(() -> {
            WindowsCpu.requireSingleGroup(2);
            return WindowsCpu.times(0, 0, 0);
        }).sample());
        assertEquals(CpuSampler.Missing.DENIED, new CpuSampler(() -> { throw WindowsCpu.failure(5); }).sample());
        assertEquals(CpuSampler.Missing.READ_FAILED, new CpuSampler(() -> { throw WindowsCpu.failure(1); }).sample());
    }

    @Test
    void inconsistentKernelDoesNotProducePercent() {
        var rows = new ArrayDeque<>(List.of(WindowsCpu.times(1, 5, 6), WindowsCpu.times(6, 7, 20)));
        var sampler = new CpuSampler(rows::remove);
        sampler.sample();
        assertEquals(CpuSampler.Missing.INVALID_INTERVAL, sampler.sample());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "nodesight.localCpu", matches = "true")
    void readsLocalIntervalWithoutReporting() throws InterruptedException {
        var sampler = new CpuSampler(new WindowsCpu());
        assertEquals(CpuSampler.Missing.BASELINE, sampler.sample());
        Thread.sleep(CpuSampler.DEFAULT_PERIOD);
        var value = assertInstanceOf(CpuSampler.Value.class, sampler.sample());
        assertTrue(value.percent() >= 0 && value.percent() <= 100);
    }
}
