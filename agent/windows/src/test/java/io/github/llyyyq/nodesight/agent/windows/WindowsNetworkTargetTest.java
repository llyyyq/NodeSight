package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;
import io.github.llyyyq.nodesight.agent.core.NetworkSampler;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static io.github.llyyyq.nodesight.agent.core.NetworkSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class WindowsNetworkTargetTest {
    private static final int SIZE = 1352;
    private String alias = "sample";
    private long luid = 0x6000001000000L;
    private int index = 7;
    private int type = 6;
    private int status = 1;
    private int error;
    private int flags;
    private int guid = 42;
    private int address = 1;
    private int length = 6;

    private void fill(Pointer row) {
        row.setLong(0, luid);
        row.setInt(8, index);
        row.setInt(12, guid);
        byte[] text = alias.getBytes(StandardCharsets.UTF_16LE);
        row.write(28, text, 0, text.length);
        row.setInt(1056, length);
        row.setByte(1097, (byte) address);
        row.setInt(1128, type);
        row.setByte(1152, (byte) flags);
        row.setInt(1156, status);
    }

    private WindowsNetwork.Target bind(int count) throws IOException {
        try (var table = new Memory(8L + SIZE * count)) {
            table.clear();
            table.setInt(0, count);
            for (int i = 0; i < count; i++) {
                fill(table.share(8L + SIZE * i));
            }
            return WindowsNetwork.bind("SAMPLE", table);
        }
    }

    private NetworkSampler reopen(WindowsNetwork.Target target) {
        return WindowsNetwork.reopen(target, row -> {
            assertTrue(row.getLong(0) == target.luid());
            assertEquals(0, row.getInt(8));
            fill(row);
            return error;
        });
    }

    private void both(NetworkSampler sampler, Missing expected) {
        assertEquals(new Sample(expected, expected), sampler.sample());
    }

    @Test
    void d01OnlyOneEligibleAliasAndNoDisclosure() throws Exception {
        var saved = bind(1);
        assertFalse(saved.toString().contains(saved.guid().toString()));
        assertFalse(saved.toString().contains(saved.permanentAddress()));
        assertThrows(IOException.class, () -> bind(0));
        assertThrows(IOException.class, () -> bind(2));
        flags = 2;
        assertThrows(IOException.class, () -> bind(1));
        flags = 0;
        type = 24;
        assertThrows(IOException.class, () -> bind(1));
        type = 6;
        guid = 0;
        assertThrows(IOException.class, () -> bind(1));
    }

    @Test
    void d02AliasMayChangeButIndexAndOutageBreakBothIntervals() throws Exception {
        var target = bind(1);
        error = 5;
        var sampler = reopen(target);
        both(sampler, Missing.DENIED);
        error = 0;
        both(sampler, Missing.BASELINE);
        alias = "changed";
        assertTrue(sampler.sample().networkRxBytesPerSec() instanceof Value);
        index++;
        both(sampler, Missing.BASELINE);
        status = 2;
        both(sampler, Missing.DOWN);
        status = 1;
        both(sampler, Missing.BASELINE);
        assertTrue(sampler.sample().networkTxBytesPerSec() instanceof Value);
    }

    @Test
    void d02IndexReuseCannotReplaceSavedCard() throws Exception {
        var sampler = reopen(bind(1));
        both(sampler, Missing.BASELINE);
        address++;
        both(sampler, Missing.TARGET_CHANGED);
        address--;
        guid++;
        both(sampler, Missing.TARGET_CHANGED);
        guid--;
        luid++;
        both(sampler, Missing.TARGET_CHANGED);
        luid--;
        type++;
        both(sampler, Missing.TARGET_CHANGED);
        type--;
        length = 0;
        both(sampler, Missing.TARGET_CHANGED);
        length = 6;
        flags = 2;
        both(sampler, Missing.UNSUPPORTED);
        flags = 0;
        both(sampler, Missing.BASELINE);
    }

    @Test
    void d01NoAddressRequiresBothStableIdentifiersAndDoesNotRelaxLaterChecks() throws Exception {
        length = 0;
        var saved = bind(1);
        assertTrue(saved.permanentAddress().isEmpty());
        var sampler = reopen(saved);
        both(sampler, Missing.BASELINE);
        guid++;
        both(sampler, Missing.TARGET_CHANGED);
        guid--;
        luid++;
        both(sampler, Missing.TARGET_CHANGED);
        luid = 0;
        assertThrows(IOException.class, () -> bind(1));
    }

    @Test
    void d01MalformedAddressDoesNotExposeLocalDetails() {
        length = 33;
        var error = assertThrows(IOException.class, () -> bind(1));
        assertNull(error.getMessage());
        assertNull(error.getCause());
        length = 6;
        address = 0;
        assertThrows(IOException.class, () -> bind(1));
    }

    private static final class Table implements WindowsNetwork.TableApi, AutoCloseable {
        final Memory data;
        int calls;
        int releases;

        Table(int count) {
            data = new Memory(8L + SIZE * count);
            data.clear();
            data.setInt(0, count);
        }

        public int GetIfTable2(PointerByReference out) {
            calls++;
            out.setValue(data);
            return 0;
        }

        public void FreeMibTable(Pointer table) {
            assertEquals(data, table);
            releases++;
        }

        public void close() { data.close(); }
    }

    @Test
    void d01OneTableExcludesAmbiguousUnsafeAndUnverifiedAliases() throws Exception {
        var names = List.of("有线 网络", "Down", "down", "Same", "SAME", "same", "loop", "filter", "bad",
                "x\nz", "x\u001b[31m", "x\u202ez", "x\u2066z", "x\u2028z", "x\u0085z", " ", "USB 2", "noIndex",
                "wired", "WIRED", "x\u200bz", "x\u2029z", "\u00a0", "\u202f", " \u00a0\u3000\u202f ",
                "x\ufffdz", " 有线\u00a0网络 2 ");
        try (var table = new Table(names.size())) {
            for (int i = 0; i < names.size(); i++) {
                alias = names.get(i);
                flags = Set.of("Down", "filter", "WIRED").contains(alias) ? 2 : 0;
                type = alias.equals("loop") ? 24 : 6;
                guid = alias.equals("bad") ? 0 : i + 1;
                index = alias.equals("noIndex") ? 0 : i + 1;
                luid++;
                length = alias.equals("USB 2") ? 0 : 6;
                fill(table.data.share(8L + SIZE * i));
            }
            var snapshot = WindowsNetwork.candidates(table);
            assertEquals(1, table.calls);
            assertEquals(1, table.releases);
            assertEquals(Set.of("有线 网络", "USB 2", " 有线\u00a0网络 2 "), snapshot.keySet());
            assertEquals(WindowsNetwork.bind("usb 2", table.data), snapshot.get("USB 2"));
            assertEquals(WindowsNetwork.bind("有线 网络", table.data), snapshot.get("有线 网络"));
            assertThrows(UnsupportedOperationException.class, snapshot::clear);
            table.data.clear();
            assertEquals(3, snapshot.size());
        }
    }

    @Test
    void d01MalformedAliasReleasesTableAndHidesDetails() throws Exception {
        try (var table = new Table(1)) {
            table.data.setMemory(8 + 28, 514, (byte) 65);
            var failure = assertThrows(IOException.class, () -> WindowsNetwork.candidates(table));
            assertNull(failure.getMessage());
            assertNull(failure.getCause());
            assertEquals(1, table.releases);
        }
    }
}
