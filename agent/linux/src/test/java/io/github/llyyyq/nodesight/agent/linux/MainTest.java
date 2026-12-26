package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.Agent;
import io.github.llyyyq.nodesight.agent.core.TcpSampler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MainTest {
    @Test
    void bindsPlatformTypesAndReopensWithoutSampling() throws IOException {
        var platform = Main.platform();
        assertEquals("linux", platform.name());
        assertSame(LinuxBinding.STORE, platform.store());
        assertInstanceOf(LinuxCpu.class, platform.cpu());
        assertInstanceOf(LinuxMemory.class, platform.memory());
        assertNotNull(platform.disk());
        assertNotNull(platform.network());
        var disk = new LinuxDisk.Target("/data area", "/private", "ext4", 7, new UUID(1, 2));
        var card = new LinuxNetwork.Target("example", 1, "00:11:22:33:44:55");
        assertEquals("/data area", platform.disk().displayName(disk));
        assertNotNull(platform.disk().reopen(disk));
        assertNotNull(platform.network().reopen(card));
        assertThrows(IOException.class, () -> platform.disk().bind("relative"));
    }

    @Test
    void expiredFamilyNeverQueriesHost() throws IOException {
        var tcp = Main.platform().tcp();
        assertNotNull(tcp);
        assertEquals(TcpSampler.Missing.TIMEOUT, tcp.read(false, () -> true));
        assertEquals(TcpSampler.Missing.TIMEOUT, tcp.read(true, () -> true));
        assertNotNull(LinuxTcp.local());
    }

    @Test
    @ResourceLock(Resources.SYSTEM_ERR)
    void invalidArgumentsOnlyShowUsage() {
        var output = new ByteArrayOutputStream();
        var previous = System.err;
        try (var capture = new PrintStream(output)) {
            System.setErr(capture);
            assertEquals(2, Agent.start(new String[0], Main.platform()));
            String usage = output.toString();
            assertTrue(usage.contains("--tcp"));
            output.reset();
            assertEquals(2, Agent.start(new String[]{"run", "private", "private"}, Main.platform()));
            assertEquals(usage, output.toString());
        } finally {
            System.setErr(previous);
        }
    }
}
