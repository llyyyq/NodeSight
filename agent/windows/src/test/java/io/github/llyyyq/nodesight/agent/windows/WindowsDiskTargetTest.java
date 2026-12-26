package io.github.llyyyq.nodesight.agent.windows;

import io.github.llyyyq.nodesight.agent.core.DiskSampler;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.util.UUID;

import static io.github.llyyyq.nodesight.agent.core.DiskSampler.*;
import static io.github.llyyyq.nodesight.agent.windows.WindowsDisk.*;
import static org.junit.jupiter.api.Assertions.*;

class WindowsDiskTargetTest implements Probe {
    private final Target original = new Target("Q:\\", new UUID(1, 2), 0xffffffffL, "NTFS");
    private Target current = original;
    private boolean denied;
    private boolean swap;
    private int reads;

    private int untilFault;
    private IOException fault;

    public Target current(String root) throws IOException {
        if (untilFault > 0 && --untilFault == 0) {
            if (fault != null) {
                throw fault;
            }
            return null;
        }
        if (denied) {
            throw new AccessDeniedException("private");
        }
        return current;
    }

    @Test
    void d02TransientChecksPreserveOnlyLockedInstance() throws IOException {
        var sampler = reopen(original, this);
        var valid = new DiskSampler.Value(100, 80);
        assertEquals(valid, sampler.sample());
        for (int check = 1; check <= 3; check++) {
            for (IOException fault : new IOException[]{null, new AccessDeniedException("private"), new IOException()}) {
                untilFault = check;
                this.fault = fault;
                assertInstanceOf(DiskSampler.Missing.class, sampler.sample());
                assertEquals(valid, sampler.sample(), "recheck after stage " + check);
            }
        }
        untilFault = 1;
        this.fault = null;
        assertInstanceOf(DiskSampler.Missing.class, sampler.sample());
        current = new Target(original.driveRoot(), original.volumeGuid(), 8, "NTFS");
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, sampler.sample());
        current = original;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, sampler.sample());
    }

    public Value capacity(UUID guid) {
        assertTrue(original.volumeGuid().equals(guid));
        reads++;
        if (swap) {
            current = new Target(original.driveRoot(), guid, 9, "NTFS");
        }
        return new Value(100, 80);
    }

    @Test
    void d01ReopenRejectsReformatRemapAndChangedType() throws Exception {
        var saved = bind(original.driveRoot(), this);
        assertEquals(new Value(100, 80), reopen(saved, this).sample());
        current = new Target(original.driveRoot(), original.volumeGuid(), 7, "NTFS");
        assertInstanceOf(Missing.class, reopen(saved, this).sample());
        current = new Target(original.driveRoot(), original.volumeGuid(), original.serialNumber(), "ReFS");
        assertInstanceOf(Missing.class, reopen(saved, this).sample());
        current = new Target(original.driveRoot(), new UUID(2, 3), original.serialNumber(), "NTFS");
        assertInstanceOf(Missing.class, reopen(saved, this).sample());
        assertEquals(1, reads);
    }

    @Test
    void d02TemporaryAbsenceDenialAndMidReadSwap() {
        current = null;
        assertThrows(IOException.class, () -> bind(original.driveRoot(), this));
        DiskSampler sampler = reopen(original, this);
        assertInstanceOf(Missing.class, sampler.sample());
        current = original;
        denied = true;
        assertEquals(Missing.DENIED, sampler.sample());
        denied = false;
        assertEquals(new Value(100, 80), sampler.sample());
        swap = true;
        assertInstanceOf(Missing.class, sampler.sample());
        swap = false;
        current = original;
        assertEquals(Missing.TARGET_CHANGED, sampler.sample());
    }

    @Test
    void d01RejectIncompleteRecords() {
        assertThrows(IllegalArgumentException.class, () -> new Target("Q:", original.volumeGuid(), 1, "NTFS"));
        assertThrows(IllegalArgumentException.class, () -> new Target("Q:\\", new UUID(0, 0), 1, "NTFS"));
        assertThrows(IllegalArgumentException.class, () -> new Target("Q:\\", original.volumeGuid(), -1, "NTFS"));
        assertThrows(IllegalArgumentException.class, () -> new Target("Q:\\", original.volumeGuid(), 1, ""));
        assertFalse(original.toString().contains(original.volumeGuid().toString()));
    }
}
