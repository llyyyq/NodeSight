package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.NetworkSampler;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.util.HashMap;
import java.util.Map;

import static io.github.llyyyq.nodesight.agent.core.NetworkSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class LinuxNetworkTargetTest implements LinuxNetwork.Card {
    private final Map<String, String> files = new HashMap<>(Map.of("type", "1", "ifindex", "1",
            "addr_assign_type", "0", "address", "00:11:22:33:44:55", "flags", "0x1", "operstate", "up",
            "rx_bytes", "8", "tx_bytes", "9"));
    private int key = 1;
    private boolean swap;
    private boolean denied;

    public Object key() throws IOException {
        if (denied) {
            throw new AccessDeniedException("private");
        }
        return key;
    }

    public String read(String field) throws IOException {
        if (swap && field.equals("tx_bytes")) {
            files.put("address", "00:11:22:33:44:66");
        }
        if (!files.containsKey(field)) {
            throw new IOException("private");
        }
        return files.get(field);
    }

    private LinuxNetwork.Target bind() throws IOException {
        return LinuxNetwork.bind("example", this);
    }

    private void both(NetworkSampler sampler, Missing expected) {
        assertEquals(new Sample(expected, expected), sampler.sample());
    }

    @Test
    void d01RequireVerifiedPermanentIdentity() throws Exception {
        var saved = bind();
        assertFalse(saved.toString().contains(saved.name()));
        assertFalse(saved.toString().contains(saved.permanentAddress()));
        for (String address : new String[]{"00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "x", "01:11:22:33:44:55"}) {
            files.put("address", address);
            assertThrows(IOException.class, this::bind);
        }
        files.put("address", "00:11:22:33:44:55");
        files.put("addr_assign_type", "3");
        assertThrows(IOException.class, this::bind);
        files.put("addr_assign_type", "0");
        files.put("type", "772");
        assertThrows(IOException.class, this::bind);
        denied = true;
        assertFalse(assertThrows(IOException.class, this::bind).toString().contains("private"));
    }

    @Test
    void d02RecoverOriginalOnlyAndRebaseOnInstanceChange() throws Exception {
        var target = bind();
        denied = true;
        var sampler = LinuxNetwork.reopen(target, this);
        both(sampler, Missing.DENIED);
        denied = false;
        both(sampler, Missing.BASELINE);
        assertTrue(sampler.sample().networkTxBytesPerSec() instanceof Value);
        files.put("ifindex", "2");
        both(sampler, Missing.BASELINE);
        key++;
        both(sampler, Missing.BASELINE);
        files.remove("rx_bytes");
        var partial = sampler.sample();
        assertEquals(Missing.READ_FAILED, partial.networkRxBytesPerSec());
        assertTrue(partial.networkTxBytesPerSec() instanceof Value);
        files.put("rx_bytes", "10");
        assertEquals(Missing.BASELINE, sampler.sample().networkRxBytesPerSec());
        swap = true;
        both(sampler, Missing.TARGET_CHANGED);
        swap = false;
        both(sampler, Missing.TARGET_CHANGED);
        files.put("address", "00:11:22:33:44:55");
        both(sampler, Missing.BASELINE);
    }

    @Test
    void d02LostProofOfPermanenceBreaksBothDirections() throws Exception {
        var sampler = LinuxNetwork.reopen(bind(), this);
        both(sampler, Missing.BASELINE);
        files.put("addr_assign_type", "1");
        both(sampler, Missing.TARGET_CHANGED);
        files.put("addr_assign_type", "0");
        both(sampler, Missing.BASELINE);
        files.put("type", "772");
        both(sampler, Missing.TARGET_CHANGED);
        files.put("type", "1");
        files.remove("address");
        both(sampler, Missing.READ_FAILED);
        files.put("address", "00:11:22:33:44:55");
        both(sampler, Missing.BASELINE);
    }
}
