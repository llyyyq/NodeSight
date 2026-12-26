package io.github.llyyyq.nodesight.center;

import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import io.github.llyyyq.nodesight.center.transport.TestCertificate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NodeSightCenterTest {
    private static TestCertificate certificate;

    @BeforeAll
    static void createCertificate(@TempDir Path directory) throws Exception {
        certificate = TestCertificate.create(directory);
    }

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errors = new ByteArrayOutputStream();

    @Test
    void versionFromClassesIdentifiesDevelopmentBuild() {
        assertEquals(0, run("--version"));
        assertEquals("NodeSight Center dev", output.toString(StandardCharsets.UTF_8).strip());
        assertEquals(0, errors.size());
    }

    @Test
    void noArgumentsExplainsTheAvailableCommand() {
        assertEquals(0, run());
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("--version"));
        assertEquals(0, errors.size());
    }

    @Test
    void unknownOptionFailsWithoutEchoingItsValue() {
        assertEquals(2, run("--unknown"));
        assertEquals(0, output.size());
        assertTrue(errors.toString(StandardCharsets.UTF_8).contains("Usage:"));
        assertFalse(errors.toString(StandardCharsets.UTF_8).contains("--unknown"));
    }

    @Test
    void helpExplainsServeAndPortDefaults() {
        assertEquals(0, run());
        var usage = output.toString(StandardCharsets.UTF_8);
        assertTrue(usage.contains("serve <data-dir> <keystore.p12> [port]"));
        assertTrue(usage.contains("8443"));
        assertTrue(usage.contains("NODESIGHT_TLS_PASSWORD"));
    }

    @Test
    void badPortsAndExtraSecretsAreUsageErrors() {
        for (String port : List.of("-1", "65536", "+1", "abc", "--password", "")) {
            assertEquals(2, run("serve", "private-dir", "private.p12", port));
        }
        assertEquals(2, run("serve", "private-dir", "private.p12", "0", "sensitive"));
        assertEquals(0, output.size());
        var text = errors.toString(StandardCharsets.UTF_8);
        assertFalse(text.contains("private"));
        assertFalse(text.contains("sensitive"));
    }

    @Test
    void missingPasswordOrUnusableStoreFailsWithoutLeakingDetails(@TempDir Path directory) throws Exception {
        var data = directory.resolve("private-dir");
        assertSafeFailure(data, certificate.keyStore(), null);
        assertSafeFailure(data, certificate.keyStore(), "wrong-private-password");
        assertSafeFailure(data, directory.resolve("missing.p12"), certificate.password());
        var malformed = Files.writeString(directory.resolve("broken.p12"), "invalid");
        assertSafeFailure(data, malformed, certificate.password());
        assertFalse(Files.exists(data.resolve("nodesight.db")));
    }

    private String assertSafeFailure(Path data, Path keys, String password) throws Exception {
        var child = launch(data, keys, password);
        try {
            child.getOutputStream().close();
            assertTrue(child.waitFor(15, TimeUnit.SECONDS));
            assertEquals(1, child.exitValue());
            assertEquals(0, child.getInputStream().readAllBytes().length);
            var message = new String(child.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            assertFalse(message.isBlank());
            assertFalse(message.contains(data.toString()));
            assertFalse(message.contains(keys.getFileName().toString()));
            assertFalse(message.contains(certificate.password()));
            assertFalse(message.contains("wrong-private-password"));
            return message;
        } finally {
            child.destroyForcibly();
        }
    }

    @Test
    void d04OnlyOneProcessOwnsDirectoryUntilQuitOrEof(@TempDir Path directory) throws Exception {
        var data = Files.createDirectory(directory.resolve("本机 数据"));
        try (var registry = DeviceRegistry.open(data.resolve("nodesight.db"))) {
            var device = registry.bind(registry.issue("重启 设备").code(), "linux", List.of()).orElseThrow();
            var session = registry.connect(device.deviceId(), device.credential(), () -> {}).orElseThrow();
            assertTrue(registry.heartbeat(session).isPresent());
        }
        for (String exit : List.of("quit", "")) {
            var child = launch(data, certificate.keyStore(), certificate.password());
            try {
                var input = child.outputWriter(StandardCharsets.UTF_8);
                var output = child.inputReader(StandardCharsets.UTF_8);
                String address = CompletableFuture.supplyAsync(() -> output.lines().findFirst().orElse(""))
                        .get(15, TimeUnit.SECONDS);
                assertTrue(address.matches("https://127[.]0[.]0[.]1:[1-9][0-9]{0,4}"));
                assertTrue(Files.isRegularFile(data.resolve("nodesight.db")));
                if (!exit.isEmpty()) {
                    var message = assertSafeFailure(data, certificate.keyStore(), certificate.password());
                    assertTrue(message.contains("already in use"));
                }
                input.write("health\nlist\nissue 中文 别名\n" + exit + "\n");
                input.close();
                assertTrue(child.waitFor(15, TimeUnit.SECONDS));
                assertEquals(0, child.exitValue());
                var health = output.readLine();
                assertTrue(health.contains("activeConnections=0 onlineDevices=0 recoveringDevices=1"));
                assertTrue(health.contains("pendingControl=0"));
                assertTrue(health.contains("lastMetricCommittedAt=UNKNOWN"));
                assertTrue(health.matches(".*jvmHeapUsedBytes=[0-9]+ .*"));
                assertFalse(health.contains("重启 设备"));
                assertEquals("devices=1", output.readLine());
                String listing = output.readLine();
                assertTrue(listing.contains("heartbeatStatus=RECOVERING"));
                assertTrue(listing.contains("alias=重启 设备"));
                assertTrue(output.readLine().startsWith("issued id="));
                var logs = new String(child.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
                assertFalse(logs.contains(certificate.password()));
                assertFalse(logs.contains(certificate.keyStore().getFileName().toString()));
                assertFalse(logs.contains(data.toString()));
                try (var channel = FileChannel.open(data.resolve("nodesight.lock"), StandardOpenOption.WRITE);
                     var lock = channel.tryLock()) {
                    assertTrue(lock != null && lock.isValid());
                }
            } finally {
                child.destroyForcibly();
            }
        }
    }

    private Process launch(Path data, Path keys, String password) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var builder = new ProcessBuilder(java, "-cp", classes, NodeSightCenter.class.getName(),
                "serve", data.toString(), keys.toString(), "0");
        builder.environment().remove("NODESIGHT_TLS_PASSWORD");
        if (password != null) {
            builder.environment().put("NODESIGHT_TLS_PASSWORD", password);
        }
        return builder.start();
    }

    private int run(String... args) {
        try (var out = new PrintStream(output, true, StandardCharsets.UTF_8);
             var err = new PrintStream(errors, true, StandardCharsets.UTF_8)) {
            return NodeSightCenter.run(args, out, err);
        }
    }
}
