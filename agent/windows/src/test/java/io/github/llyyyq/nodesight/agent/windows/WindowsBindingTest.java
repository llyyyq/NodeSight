package io.github.llyyyq.nodesight.agent.windows;

import io.github.llyyyq.nodesight.agent.core.Binding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static io.github.llyyyq.nodesight.agent.windows.WindowsBinding.STORE;
import static org.junit.jupiter.api.Assertions.*;

class WindowsBindingTest {
    @TempDir Path dir;
    private final WindowsDisk.Target disk = new WindowsDisk.Target("Q:\\", new UUID(4, 7), 0xffffffffL, "NTFS");
    private final WindowsNetwork.Target card = new WindowsNetwork.Target(Long.MIN_VALUE, new UUID(8, 3), 6, "");

    private Binding binding(List<String> capabilities) {
        return new Binding("https://127.0.0.1:443", "test", new UUID(1, 2).toString(), "private", capabilities);
    }

    @Test
    void d01EverySubsetAndNoUnselectedTargets() throws Exception {
        var options = List.of("memory", "disk", "network", "tcp");
        for (int mask = 0; mask < 16; mask++) {
            var capabilities = new ArrayList<>(List.of("cpu"));
            for (int bit = 0; bit < options.size(); bit++) {
                if ((mask & (1 << bit)) != 0) {
                    capabilities.add(options.get(bit));
                }
            }
            var selected = binding(capabilities);
            var volume = capabilities.contains("disk") ? disk : null;
            var network = capabilities.contains("network") ? card : null;
            var data = dir.resolve(Integer.toString(mask));
            assertDoesNotThrow(() -> STORE.save(data, selected, volume, network));
            var loaded = STORE.load(data);
            assertEquals(selected, loaded.binding());
            assertEquals(volume, loaded.disk());
            assertEquals(network, loaded.network());
            String text = Files.readString(data.resolve("binding.json"));
            assertEquals(volume != null || network != null, text.contains("\"targets\""));
            assertEquals(volume != null, text.contains("\"volumeGuid\""));
            assertEquals(network != null, text.contains("\"luid\""));
            assertFalse(text.contains("index"));
            assertFalse(loaded.toString().contains("private"));
        }
    }

    @Test
    void d01RejectNonCanonicalOrCoercedFields() throws Exception {
        assertDoesNotThrow(() -> STORE.save(dir, binding(List.of("cpu", "disk", "network")), disk, card));
        Path file = dir.resolve("binding.json");
        String good = Files.readString(file);
        for (String bad : List.of(good.replace("windows", "linux"), good.replace("windows", "WINDOWS"),
                good.replace("4294967295", "4294967296"), good.replace("4294967295", "0"),
                good.replace("4294967295", "\"4294967295\""), good.replace("4294967295", "1.0"),
                good.replace(Long.toString(Long.MIN_VALUE), "-9223372036854775809"),
                good.replace("\"type\":6", "\"type\":4294967302"),
                good.replace("\"type\":6", "\"type\":6,\"type\":6"),
                good.replace("\"permanentAddress\":\"\"", "\"permanentAddress\":null"),
                good.replace("\"luid\":", "\"index\":7,\"luid\":"),
                good.replace(disk.volumeGuid().toString(), "private"))) {
            assertFalse(good.equals(bad));
            Files.writeString(file, bad);
            var error = assertThrows(IOException.class, () -> STORE.load(dir));
            assertFalse(error.toString().contains("private"));
            assertNull(error.getCause());
        }
    }
}
