package io.github.llyyyq.nodesight.agent.linux;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static io.github.llyyyq.nodesight.agent.core.DiskSampler.*;

class LinuxDiskTest {
    private static final String MOUNT = "35 1 8:1 / /data\\040a\\134b rw shared:1 - ext4 /dev/test rw\n";

    private LinuxDisk.Mount match(String data) throws Exception {
        return LinuxDisk.mount(new BufferedReader(new StringReader(data)), "/data a\\b");
    }

    @Test
    void d02MatchExactLocalMountIncludingEscapesAndReuse() throws Exception {
        var id = match(MOUNT);
        assertNotNull(id);
        assertEquals(35, id.id());
        assertEquals(2049, id.device());
        assertNull(match(MOUNT.replace("8:1", "4294967296:1")));
        assertNull(match(MOUNT.replace("35 ", "999999999999999999999 ")));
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
    void d02RequireOneValidDescriptorMountId() throws Exception {
        var valid = new StringReader("pos:\t0\nflags:\t02304000\nmnt_id:\t35\nino:\t2\n");
        assertEquals(35, LinuxDisk.mountId(new BufferedReader(valid)));
        for (String bad : new String[]{"", "ino: 35", "mnt_id: 0", "mnt_id: -1", "mnt_id: 1 2",
                "mnt_id: 35\nmnt_id: 35", "mnt_id: 999999999999999999999"}) {
            assertThrows(IOException.class, () -> LinuxDisk.mountId(new BufferedReader(new StringReader(bad))));
        }
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "nodesight.localDisk", matches = "true")
    void systemVolume() {
        var sample = LinuxDisk.system().sample();
        assumeTrue(sample != Missing.UNSUPPORTED, "Requires x86-64 glibc LP64 and openat2");
        assumeTrue(sample != Missing.UNKNOWN_TARGET, "Requires an exact supported local block mount");
        assertTrue(sample instanceof Value);
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "nodesight.localDiskTarget", matches = "true")
    void persistentSystemVolume() throws IOException {
        var target = LinuxDisk.bindSystem();
        for (int attempt = 0; attempt < 2; attempt++) {
            var sample = LinuxDisk.reopen(target).sample();
            assertTrue(sample instanceof Value value && value.totalBytes() > 0
                    && value.availableBytes() >= 0 && value.availableBytes() <= value.totalBytes(),
                    "Persistent system volume did not yield a valid snapshot");
        }
    }
}
