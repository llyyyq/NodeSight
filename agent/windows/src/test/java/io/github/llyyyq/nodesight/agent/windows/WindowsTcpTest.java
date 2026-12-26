package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.util.concurrent.atomic.AtomicInteger;

import static io.github.llyyyq.nodesight.agent.core.TcpSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class WindowsTcpTest {
    @Test
    void d02StateOnlyOnBothLayouts() {
        for (boolean v6 : new boolean[]{false, true}) {
            var result = WindowsTcp.read(v6, () -> false, (data, size) -> {
                data.setInt(0, 3);
                int stride = v6 ? 52 : 20;
                data.setInt(4, 5);
                data.setInt(4 + stride, 8);
                data.setInt(4 + 2 * stride, 2);
                return 0;
            });
            assertEquals(new Value(1), result);
        }
        assertEquals(new Value(0), WindowsTcp.read(false, () -> false, (data, size) -> {
            data.setInt(0, 0);
            return 0;
        }));
    }

    @Test
    void d02BoundAllocationRetriesAndFailures() {
        var calls = new AtomicInteger();
        assertEquals(Missing.LIMIT, WindowsTcp.read(true, () -> false, (data, size) -> {
            calls.incrementAndGet();
            size.setInt(0, size.getInt(0) * 2);
            return 122;
        }));
        assertEquals(3, calls.get());
        assertEquals(Missing.LIMIT, WindowsTcp.read(false, () -> false, (data, size) -> {
            size.setInt(0, -1);
            return 122;
        }));
        assertEquals(Missing.INVALID_DATA, WindowsTcp.read(false, () -> false, (data, size) -> {
            data.setInt(0, -1);
            return 0;
        }));
        assertEquals(Missing.DENIED, WindowsTcp.read(false, () -> false, (data, size) -> 5));
        assertEquals(Missing.UNSUPPORTED, WindowsTcp.read(true, () -> false, (data, size) -> 50));
        assertEquals(Missing.TIMEOUT, WindowsTcp.read(true, () -> true, (data, size) -> fail()));
    }

    @Test
    void d02ResizeThenReleaseAllNativeBuffers() {
        var buffers = new java.util.ArrayList<Memory>();
        var result = WindowsTcp.read(true, () -> false, (data, size) -> {
            buffers.add(data);
            buffers.add(size);
            if (buffers.size() == 2) {
                size.setInt(0, size.getInt(0) + 52);
                return 122;
            }
            assertFalse(buffers.getFirst().valid());
            data.setInt(0, 1);
            data.setInt(4, 13);
            return 0;
        });
        assertEquals(Missing.INVALID_DATA, result);
        assertEquals(4, buffers.size());
        assertTrue(buffers.stream().noneMatch(Memory::valid));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @EnabledIfSystemProperty(named = "nodesight.localTcp", matches = "true")
    void localTables() {
        assertTrue(WindowsTcp.local().sample() instanceof Value);
    }
}
