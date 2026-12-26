package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import io.github.llyyyq.nodesight.agent.core.NetworkSampler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static io.github.llyyyq.nodesight.agent.core.NetworkSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class WindowsNetworkTest {
    private long luid = 42;
    private long guid = 17;
    private int status = 1;
    private int type = 6;
    private int error;

    private int query(Memory row) {
        assertEquals(1352, row.size());
        assertEquals(0, row.getLong(0));
        assertEquals(7, row.getInt(8));
        row.setLong(0, luid);
        row.setLong(12, guid);
        row.setInt(1128, type);
        row.setInt(1156, status);
        row.setLong(1208, Long.MIN_VALUE);
        row.setLong(1280, -1);
        return error;
    }

    @Test
    void d02BasicRowWithUnsignedCountersAndIdentityChecks() {
        var reading = WindowsNetwork.read(7, this::query);
        assertEquals(new Octets(Long.MIN_VALUE), reading.rx());
        assertEquals(new Octets(-1), reading.tx());
        assertNotNull(reading.identity());
        assertEquals(Missing.TARGET_CHANGED, WindowsNetwork.read(7, row -> {
            query(row);
            row.setInt(8, 8);
            return 0;
        }).rx());
        guid = 0;
        assertEquals(Missing.INVALID_DATA, WindowsNetwork.read(7, this::query).rx());
    }

    @Test
    void d02SameIndexDoesNotAuthorizeReplacement() {
        var sampler = new NetworkSampler(() -> WindowsNetwork.read(7, this::query));
        assertEquals(Missing.BASELINE, sampler.sample().networkRxBytesPerSec());
        guid++;
        assertEquals(Missing.TARGET_CHANGED, sampler.sample().networkRxBytesPerSec());
        guid--;
        luid++;
        assertEquals(Missing.TARGET_CHANGED, sampler.sample().networkTxBytesPerSec());
        luid--;
        assertEquals(Missing.BASELINE, sampler.sample().networkTxBytesPerSec());
        status = 2;
        assertEquals(Missing.DOWN, sampler.sample().networkRxBytesPerSec());
        status = 1;
        assertEquals(Missing.BASELINE, sampler.sample().networkRxBytesPerSec());
    }

    @Test
    void d02NoFallbackOnMissingTargetOrDeniedAccess() {
        assertTrue(WindowsNetwork.read(0, row -> fail()).rx() instanceof Missing);
        type = 24;
        assertEquals(Missing.UNSUPPORTED, WindowsNetwork.read(7, this::query).rx());
        error = 5;
        assertEquals(Missing.DENIED, WindowsNetwork.read(7, this::query).tx());
        error = 2;
        assertEquals(Missing.READ_FAILED, WindowsNetwork.read(7, this::query).tx());
    }

    @Test
    void d02QueryFailureReleasesNativeBufferAndRequiresNewBaseline() {
        var holder = new java.util.concurrent.atomic.AtomicReference<Memory>();
        var sampler = new NetworkSampler(() -> WindowsNetwork.read(7, row -> {
            holder.set(row);
            if (error != 0) {
                throw new IllegalStateException("private");
            }
            return query(row);
        }));
        assertEquals(Missing.BASELINE, sampler.sample().networkRxBytesPerSec());
        assertFalse(holder.get().valid());
        error = 1;
        assertEquals(Missing.READ_FAILED, sampler.sample().networkRxBytesPerSec());
        assertFalse(holder.get().valid());
        error = 0;
        assertEquals(Missing.BASELINE, sampler.sample().networkRxBytesPerSec());
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @EnabledIfSystemProperty(named = "nodesight.localNetwork", matches = "true")
    void localInterface() {
        int index = Integer.getInteger("nodesight.networkIndex", 0);
        assertTrue(index > 0, "Explicit nodesight.networkIndex required");
        var sampler = WindowsNetwork.select(index);
        assertTrue(sampler.sample().networkRxBytesPerSec() == Missing.BASELINE);
        var next = sampler.sample();
        assertTrue(next.networkRxBytesPerSec() instanceof Value && next.networkTxBytesPerSec() instanceof Value);
    }
}
