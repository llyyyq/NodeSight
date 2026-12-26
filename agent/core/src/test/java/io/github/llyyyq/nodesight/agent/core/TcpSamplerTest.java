package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.nio.file.AccessDeniedException;
import java.util.concurrent.atomic.AtomicLong;

import static io.github.llyyyq.nodesight.agent.core.TcpSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class TcpSamplerTest {
    private Sample combine(Family v4, Family v6) {
        return new TcpSampler((ipv6, budget) -> ipv6 ? v6 : v4).sample();
    }

    @Test
    void d02OnlyProvenDisabledStackMayBeOmitted() {
        var off = Disabled.CONFIRMED;
        assertEquals(new Value(5), combine(new Value(2), new Value(3)));
        assertEquals(new Value(0), combine(new Value(0), off));
        assertEquals(new Value(3), combine(off, new Value(3)));
        assertEquals(Missing.UNSUPPORTED, combine(off, off));
        assertEquals(Missing.INVALID_DATA, combine(new Value(Long.MAX_VALUE), new Value(1)));
        for (var failure : Missing.values()) {
            assertEquals(failure, combine(new Value(1), failure));
            assertEquals(failure, combine(failure, new Value(1)));
        }
        assertEquals(Missing.DENIED, new TcpSampler((ipv6, budget) -> {
            throw new AccessDeniedException("private");
        }).sample());
    }

    @Test
    void d02OneBudgetForBothStacks() {
        var now = new AtomicLong();
        var sampler = new TcpSampler((ipv6, budget) -> {
            now.addAndGet(750_000_000L);
            return new Value(1);
        }, now::get);
        assertEquals(Missing.TIMEOUT, sampler.sample());
    }
}
