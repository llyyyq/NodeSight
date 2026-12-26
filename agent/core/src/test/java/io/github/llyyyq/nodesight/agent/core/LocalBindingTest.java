package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LocalBindingTest {
    @TempDir Path dir;
    private final Binding cpu = new Binding("https://127.0.0.1:443", "test",
            UUID.randomUUID().toString(), "dummy");

    @Test
    void d01DoNotPublishUnreadableOversizedBinding() {
        var huge = new Binding(cpu.center(), cpu.certificate(), cpu.deviceId(), "x".repeat(65536));
        assertThrows(IOException.class, () -> huge.save(dir));
        assertFalse(Files.exists(Binding.destination(dir)));
    }

    @Test
    void d01RejectCoercionNullDuplicateAndCorruptionWithoutEcho() throws Exception {
        cpu.save(dir);
        Path file = Binding.destination(dir);
        String good = Files.readString(file);
        for (String bad : List.of(good.replace("\"dummy\"", "12345"), good.replace("\"test\"", "null"),
                good.replace("\"dummy\"", "\"dummy\",\"credential\":\"private\""),
                good.replace("\"cpu\"", "true"), good.replace("\"cpu\"", "\"cpu\",\"cpu\""),
                good.replace("\"cpu\"", "\"memory\""), good.replace("\"cpu\"", "\"cpu\",\"future\""),
                good.replace("\"cpu\"", "\"cpu\",\"network\""), good.replace("\"cpu\"", "\"cpu\",\"disk\""),
                good.replace("[\"cpu\"]", "null"), good.replace("\"dummy\"", "\"dummy\",\"targets\":null"),
                good.replace(cpu.deviceId(), "private"), good.replace(cpu.center(), "private"), good + "{}",
                good + " ".repeat(65536), "private")) {
            Files.writeString(file, bad);
            var error = assertThrows(IOException.class, () -> Binding.load(dir));
            assertFalse(error.toString().contains("private"));
            assertNull(error.getCause());
        }
    }

    @Test
    void d01TcpIsIndependentButCannotRunAsCpuOnly() throws Exception {
        cpu.save(dir);
        Path file = Binding.destination(dir);
        Files.writeString(file, Files.readString(file).replace("\"cpu\"", "\"cpu\",\"tcp\""));
        assertThrows(IOException.class, () -> Binding.load(dir));
    }
}
