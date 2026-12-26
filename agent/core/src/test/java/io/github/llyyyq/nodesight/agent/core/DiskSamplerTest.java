package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.AccessDeniedException;

import static io.github.llyyyq.nodesight.agent.core.DiskSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class DiskSamplerTest {
    private static class Volume implements Source {
        String id = "first";
        boolean swap;
        int reads;

        public String identity() throws IOException {
            return id;
        }

        public Value capacity(String identity) {
            reads++;
            if (swap) {
                id = "second";
            }
            return new Value(Long.MAX_VALUE, 0);
        }
    }

    @Test
    void d02ZeroAvailableIsValidButVolumeChangesAreNot() {
        var volume = new Volume();
        var sampler = new DiskSampler(volume);
        assertEquals(new Value(Long.MAX_VALUE, 0), sampler.sample());
        volume.swap = true;
        assertEquals(Missing.TARGET_CHANGED, sampler.sample());
        assertEquals(Missing.TARGET_CHANGED, sampler.sample());
        assertEquals(2, volume.reads);
    }

    @Test
    void d02UnknownTargetCannotBindToLaterReplacement() {
        var volume = new Volume();
        volume.id = null;
        var sampler = new DiskSampler(volume);
        volume.id = "new";
        assertEquals(Missing.UNKNOWN_TARGET, sampler.sample());
        assertEquals(0, volume.reads);
        assertEquals(Missing.DENIED, new DiskSampler(new Volume() {
            public String identity() throws IOException {
                throw new AccessDeniedException("private");
            }
        }).sample());
    }

    @Test
    void d02InvalidBytes() {
        assertThrows(IllegalArgumentException.class, () -> new Value(0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Value(1, -1));
        assertThrows(IllegalArgumentException.class, () -> new Value(1, 2));
    }
}
