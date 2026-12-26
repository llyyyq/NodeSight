package io.github.llyyyq.nodesight.center;

import io.github.llyyyq.nodesight.center.device.DeviceRegistry;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** 通过终端的只读命令观察结果，不开放生产管理入口。 */
public final class ConsoleProbe {
    private ConsoleProbe() {}

    public static String query(DeviceRegistry registry, String deviceId) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new PrintStream(bytes, true, UTF_8)) {
            var commands = new StringReader("list\nhistory " + deviceId + "\n");
            assertEquals(0, OwnerConsole.run(registry, commands, out));
        }
        return bytes.toString(UTF_8);
    }
}
