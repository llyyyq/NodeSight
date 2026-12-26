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
        assertEquals(new Value(1), table(true, ROW));
    }

    private Family table(boolean v6, String rows) throws Exception {
        if (!v6) {
            return parse(HEADER + rows, false);
        }
        return parse(HEADER.replace("rem_address", "remote_address")
                + rows.replace("00000000:0000 ", "0".repeat(32) + ":0000 "), true);
    }

    @Test
    void d02CorruptRequiredColumnsInvalidateWholeTable() throws Exception {
        String[] fields = ROW.strip().split(" ");
        String[][] invalid = {
                {"garbage", "0000000000000000", "0000000:00000000", "00000000:0000000",
                        "00000000:00000000:00000000", "00000000:0000000G"},
                {"xx:00000000", "05:00000000", "0:00000000", "00:0000000", "01:0000000X", "00::00000000"},
                {"z0000000", "0000000", "00000000:"},
                {"-1", "uid"}, {"1.2", "?"}, {"12Z", "-"}
        };
        for (boolean v6 : new boolean[]{false, true}) {
            for (int i = 0; i < invalid.length; i++) {
                for (String bad : invalid[i]) {
                    String[] row = fields.clone();
                    row[i + 4] = bad;
                    assertEquals(Missing.INVALID_DATA, table(v6, ROW + String.join(" ", row) + "\n"),
                            "Invalid required column " + (i + 5));
                }
            }
        }
    }

    @Test
    void d02BothLayoutsAcceptTimeWaitListenerAndWideFields() throws Exception {
        String prefix = ROW.substring(0, ROW.indexOf(" 01 "));
        String rows = prefix + " 06 00000000:00000000 03:000000FA 00000000 0 0 0 3 0\n"
                + prefix + " 0A 00000000:00000001 00:00000000 00000000 100001 0 123456789 2 0 100 0 0 10 -1  \n"
                + prefix + " 01 ffffffff:80000000 04:100000000 0000000a 4294967295 0 18446744073709551615\n";
        assertEquals(new Value(1), table(false, rows));
        assertEquals(new Value(1), table(true, rows));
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
