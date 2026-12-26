package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.NetworkSampler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.util.HashMap;
import java.util.Map;

import static io.github.llyyyq.nodesight.agent.core.NetworkSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class LinuxNetworkTest {
    private final Map<String, String> files = new HashMap<>(Map.of(
            "ifindex", "7", "flags", "0x1003", "operstate", "up",
            "rx_bytes", "18446744073709551615", "tx_bytes", "9223372036854775808"));
    private int key = 1;
    private boolean replaced;

    private final LinuxNetwork.Card card = new LinuxNetwork.Card() {
        public Object key() { return key; }

        public String read(String field) throws IOException {
            if (replaced && field.equals("rx_bytes")) {
                key++;
            }
            String data = files.get(field);
            if (data == null) {
                throw new AccessDeniedException("private");
            }
            return data;
        }
    };

    @Test
    void d02UnsignedDecimalAndIndependentFailures() throws Exception {
        assertEquals(new Octets(-1), LinuxNetwork.read(card).rx());
        assertEquals(new Octets(Long.MIN_VALUE), LinuxNetwork.read(card).tx());
        for (String invalid : new String[]{"", "+1", "-1", "18446744073709551616", "1 2", "xx"}) {
            files.put("rx_bytes", invalid);
            var row = LinuxNetwork.read(card);
            assertEquals(Missing.INVALID_DATA, row.rx());
            assertEquals(new Octets(Long.MIN_VALUE), row.tx());
        }
        files.remove("tx_bytes");
        assertEquals(Missing.DENIED, LinuxNetwork.read(card).tx());
    }

    @Test
    void d02SameNameAndIndexCannotAdoptNewDirectory() throws Exception {
        var sampler = new NetworkSampler(() -> LinuxNetwork.read(card));
        assertEquals(Missing.BASELINE, sampler.sample().networkRxBytesPerSec());
        key++;
        assertEquals(Missing.TARGET_CHANGED, sampler.sample().networkRxBytesPerSec());
        key--;
        files.put("ifindex", "8");
        assertEquals(Missing.TARGET_CHANGED, sampler.sample().networkTxBytesPerSec());
        files.put("ifindex", "7");
        assertEquals(Missing.BASELINE, sampler.sample().networkTxBytesPerSec());
        replaced = true;
        assertEquals(Missing.TARGET_CHANGED, LinuxNetwork.read(card).rx());
    }

    @Test
    void d02RejectLoopbackDownAndUntrustedNames() throws Exception {
        for (String name : new String[]{"", "..", "lo", "../eth", "x/y", "/sys", "x".repeat(16)}) {
            assertTrue(LinuxNetwork.select(name).sample().networkRxBytesPerSec() instanceof Missing);
        }
        files.put("flags", "0x9");
        assertEquals(Missing.UNSUPPORTED, LinuxNetwork.read(card).rx());
        files.put("flags", "0x1");
        files.put("operstate", "down");
        assertEquals(Missing.DOWN, LinuxNetwork.read(card).rx());
    }

    @Test
    void d02IndexMustRemainStableUntilBothCountersAreRead() throws Exception {
        var changing = new LinuxNetwork.Card() {
            public Object key() { return 1; }

            public String read(String field) throws IOException {
                if (field.equals("tx_bytes")) {
                    files.put("ifindex", "8");
                }
                return card.read(field);
            }
        };
        assertEquals(Missing.TARGET_CHANGED, LinuxNetwork.read(changing).tx());
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "nodesight.localNetwork", matches = "true")
    void localInterface() {
        String name = System.getProperty("nodesight.networkName", "");
        assertFalse(name.isBlank(), "Explicit nodesight.networkName required");
        var sampler = LinuxNetwork.select(name);
        assertTrue(sampler.sample().networkRxBytesPerSec() == Missing.BASELINE);
        var next = sampler.sample();
        assertTrue(next.networkRxBytesPerSec() instanceof Value && next.networkTxBytesPerSec() instanceof Value);
    }
}
