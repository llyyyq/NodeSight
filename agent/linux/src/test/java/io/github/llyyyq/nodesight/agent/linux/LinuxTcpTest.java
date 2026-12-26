package io.github.llyyyq.nodesight.agent.linux;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;

import static io.github.llyyyq.nodesight.agent.core.TcpSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class LinuxTcpTest {
    private static final String HEADER = " sl local_address rem_address st tx_queue rx_queue tr tm->when retrnsmt uid timeout inode\n";
    private static final String ROW = " 0: 00000000:0000 00000000:0000 01 00000000:00000000 00:00000000 00000000 0 0 0\n";

    private Family parse(String text, boolean v6) throws Exception {
        var input = new ByteArrayInputStream(text.getBytes(StandardCharsets.US_ASCII));
        return LinuxTcp.scan(input, v6, () -> false);
    }

    @Test
    void d02CountEstablishedOnly() throws Exception {
        assertEquals(new Value(0), parse(HEADER, false));
        assertEquals(new Value(300), parse(HEADER + ROW.repeat(300), false));
        assertEquals(new Value(1), parse(HEADER + ROW + ROW.replace(" 01 ", " 08 ")
                + ROW.replace(" 01 ", " 0A "), false));
        String v6 = HEADER.replace("rem_address", "remote_address")
                + ROW.replace("00000000:0000 ", "0".repeat(32) + ":0000 ");
        assertEquals(new Value(1), parse(v6, true));
    }

    @Test
    void d02RejectTruncatedMalformedAndOversizedInput() throws Exception {
        for (String bad : new String[]{"", "unknown\n", HEADER + ROW.stripTrailing(), HEADER + "broken\n",
                HEADER + ROW.replace(" 01 ", " FF "), HEADER + ROW.replace(" 01 ", " xx "),
                HEADER + ROW.replace(" 01 ", " 01\n"), HEADER + " ".repeat(4097) + "\n"}) {
            assertTrue(parse(bad, false) instanceof Missing);
        }
        assertEquals(Missing.TIMEOUT, LinuxTcp.scan(new ByteArrayInputStream(new byte[0]), false, () -> true));
    }

    @Test
    void d02AbsentTableRequiresSeparateProof() throws Exception {
        assertEquals(Missing.READ_FAILED, LinuxTcp.absent(() -> { throw new NoSuchFileException(""); }));
        assertEquals(Missing.READ_FAILED, LinuxTcp.absent(() -> "0"));
        assertEquals(Disabled.CONFIRMED, LinuxTcp.absent(() -> "1"));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    @EnabledIfSystemProperty(named = "nodesight.localTcp", matches = "true")
    void localTables() {
        assertTrue(LinuxTcp.local().sample() instanceof Value);
    }
}
