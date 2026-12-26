package io.github.llyyyq.nodesight.agent.linux;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.BufferedReader;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.*;
import static io.github.llyyyq.nodesight.agent.core.DiskSampler.*;

class LinuxDiskTest {
    private static final String MOUNT = "35 1 8:1 / /data\\040a\\134b rw shared:1 - ext4 /dev/test rw\n";

    private String match(String data) throws Exception {
        return LinuxDisk.mount(new BufferedReader(new StringReader(data)), "/data a\\b");
    }

    @Test
    void d02MatchExactLocalMountIncludingEscapesAndReuse() throws Exception {
        var id = match(MOUNT);
        assertNotNull(id);
        assertNotEquals(id, match(MOUNT.replace("35 ", "36 ")));
        assertNotEquals(id, match(MOUNT.replace("8:1", "8:2")));
        assertNotEquals(id, match(MOUNT.replace("/dev/test", "/dev/other")));
        assertNotEquals(id, match(MOUNT.replace(" / ", " /sub ")));
        assertNull(match("1 0 8:2 / / rw - ext4 /dev/root rw\n"));
        assertNull(match(MOUNT + MOUNT));
        assertNull(match(MOUNT.replace("ext4", "nfs")));
        assertNull(match(MOUNT.replace("\\040", "\\041")));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "nodesight.localDisk", matches = "true")
    void systemVolume() {
        assertTrue(LinuxDisk.system().sample() instanceof Value);
    }
}
