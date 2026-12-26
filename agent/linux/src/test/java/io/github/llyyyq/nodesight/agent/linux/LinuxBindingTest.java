package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.Binding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static io.github.llyyyq.nodesight.agent.linux.LinuxBinding.STORE;
import static org.junit.jupiter.api.Assertions.*;

class LinuxBindingTest {
    @TempDir Path dir;
    private final LinuxDisk.Target disk = new LinuxDisk.Target("/synthetic", "/root one", "ext4",
            Long.MAX_VALUE, new UUID(1, 2));
    private final LinuxNetwork.Target card = new LinuxNetwork.Target("example", 1, "00:11:22:33:44:55");

    private Binding binding(String... capabilities) {
        return new Binding("https://127.0.0.1:443", "test", new UUID(5, 9).toString(), "private", List.of(capabilities));
    }

    @Test
    void d01PureDataRoundTripAndNoReplacement() throws Exception {
        var selected = binding("cpu", "network", "disk", "tcp");
        assertDoesNotThrow(() -> STORE.save(dir, selected, disk, card));
        assertThrows(IOException.class, () -> STORE.save(dir, binding("cpu"), null, null));
        var loaded = STORE.load(dir);
        assertEquals(selected, loaded.binding());
        assertEquals(disk, loaded.disk());
        assertEquals(card, loaded.network());
        assertFalse(loaded.toString().contains("synthetic"));
        String text = Files.readString(dir.resolve("binding.json"));
        assertTrue(text.contains("\"platform\":\"linux\""));
        assertFalse(text.contains("mountId") || text.contains("ifindex") || text.contains("fileKey"));
    }

    @Test
    void d01ScopeMismatchCannotPublish() {
        assertThrows(IOException.class, () -> STORE.save(dir, binding("cpu"), disk, null));
        assertThrows(IOException.class, () -> STORE.save(dir, binding("cpu", "tcp"), null, card));
        assertThrows(IOException.class, () -> STORE.save(dir, binding("cpu", "disk"), null, null));
        assertThrows(IOException.class, () -> STORE.save(dir, binding("cpu", "disk", "network"), disk, null));
        assertFalse(Files.exists(dir.resolve("binding.json")));
    }

    @Test
    void d01CorruptionAndMissingFieldsFailClosed() throws Exception {
        assertDoesNotThrow(() -> STORE.save(dir, binding("cpu", "disk", "network"), disk, card));
        var file = dir.resolve("binding.json");
        String good = Files.readString(file);
        for (String bad : List.of(good.replace("\"targets\":", "\"targets\":null,\"targets\":"),
                good.replace("\"platform\":\"linux\"", "\"platform\":null"),
                good.replace("\"platform\":\"linux\",", ""),
                good.replace("\"platform\":", "\"other\":{},\"platform\":"),
                good.replace("[\"cpu\",\"disk\",\"network\"]", "[\"cpu\",\"network\"]"),
                good.replace("\"network\":{", "\"network\":null,\"extra\":{"),
                good.replace("\"disk\":{", "\"volume\":{"),
                good.replace("\"mountRoot\":", "\"mountId\":1,\"mountRoot\":"),
                good.replace("/synthetic", "/../private"), good.replace("ext4", "xfs"),
                good.replace(Long.toString(Long.MAX_VALUE), "9223372036854775808"),
                good.replace(Long.toString(Long.MAX_VALUE), "1.5"),
                good.replace("example", "lo"), good.replace(card.permanentAddress(), "private"),
                good.replace("\"type\":1", "\"type\":true"))) {
            assertFalse(good.equals(bad));
            Files.writeString(file, bad);
            var error = assertThrows(IOException.class, () -> STORE.load(dir));
            assertNull(error.getCause());
            assertFalse(error.toString().contains("private") || error.toString().contains("synthetic"));
        }
    }
}
