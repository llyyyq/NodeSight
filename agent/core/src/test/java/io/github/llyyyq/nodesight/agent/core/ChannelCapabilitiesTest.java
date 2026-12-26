package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChannelCapabilitiesTest {
    private final CpuSampler cpu = new CpuSampler(() -> fail("Unexpected CPU read"));

    private Binding binding(String... enabled) {
        return new Binding("https://127.0.0.1:443", "test", UUID.randomUUID().toString(), "dummy", List.of(enabled));
    }

    // 不提供客户端。若校验遗漏，第一次访问客户端即失败，不会建立连接或重试。
    @Test
    void requiresCpuBeforeConnecting() {
        var channel = new Channel(null, binding("cpu"), null, null);
        assertThrows(IOException.class, channel::run);
    }

    @Test
    void requiresSelectedMemoryBeforeConnecting() {
        var channel = new Channel(null, binding("cpu", "memory"), cpu, null);
        assertThrows(IOException.class, channel::run);
    }

    @Test
    void requiresEachSelectedHostSamplerBeforeConnecting() {
        for (String capability : List.of("disk", "network", "tcp")) {
            var channel = new Channel(null, binding("cpu", capability), cpu, null, null, null, null);
            assertThrows(IOException.class, channel::run, capability);
        }
    }
}
