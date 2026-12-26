package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "nodesight.packagedCpu", matches = "true")
class PackagedCpuTest {
    private static final Path ROOT = Path.of("../..").toAbsolutePath().normalize();
    private static final Path BIN = Path.of(System.getProperty("java.home"), "bin");
    private static final Pattern CPU = Pattern.compile(
            "(?i)\\bcpu(?:Percent)?\\s*[:=]\\s*(\\d+(?:\\.\\d+)?)(?=%|\\s|$)");
    private final String password = UUID.randomUUID().toString();
    @TempDir
    Path temp;

    @Test
    @Timeout(120)
    void d01ToD04PackagedCpuLifecycle() throws Exception {
        Path data = temp.resolve("agent");
        Path jar = ROOT.resolve("agent/windows/target/nodesight-agent-windows.jar");
        assertTrue(Files.isRegularFile(jar), "Build Windows agent first");
        Path certificate = generateCertificate();
        Process agent = null;
        String id;
        int port;
        try {
            try (var center = new Center(0)) {
                String url = center.line();
                port = Binding.target(url).getPort();
                // 仅用测试输入替代交互终端，仍走实际兑换和凭据落盘。
                Agent.bind(data, url, certificate, "windows", () -> "YES", () -> {
                    try {
                        var code = Pattern.compile("\\bcode=(\\S+)").matcher(center.command("issue cpu-test"));
                        assertTrue(code.find(), "Invitation not issued");
                        return code.group(1).toCharArray();
                    } catch (Exception failure) {
                        throw new AssertionError("Invitation unavailable");
                    }
                });
                id = Binding.load(data).deviceId();
                agent = launch(BIN.resolve("java.exe").toString(), "-jar", jar.toString(), "run", data.toString())
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                center.await("list", row -> row.contains(id) && row.contains("ONLINE"), "first heartbeat");
                String history = "history " + id + " 15";
                assertFalse(center.command(history).contains("error invalid command"),
                        "HTTPS binding and first WSS heartbeat passed, center lacks history");
                center.await("list", PackagedCpuTest::fresh, "first CPU");
                center.await(history, PackagedCpuTest::sample, "CPU history");
                center.change("pause", id);
                center.await("list", row -> row.contains("PAUSED"), "pause");
                awaitPausedHeartbeat(center);
                long paused = samples(center.command(history));
                awaitPausedHeartbeat(center);
                assertTrue(samples(center.command(history)) == paused, "CPU reported during pause");
                center.change("resume", id);
                center.await(history, rows -> samples(rows) > paused, "new CPU after resume");
                center.await("list", PackagedCpuTest::fresh, "fresh after resume");
                center.quit();
            }
            try (var center = new Center(port)) {
                assertTrue(port == Binding.target(center.line()).getPort());
                center.await("list", row -> row.contains(id) && row.contains("ONLINE") && fresh(row), "reconnect");
                center.change("revoke", id);
                assertTrue(agent.waitFor(12, TimeUnit.SECONDS), "Agent did not stop after revocation");
                assertEquals(1, agent.exitValue());
                center.quit();
            }
        } finally {
            if (agent != null) {
                stop(agent);
            }
        }
    }

    private void awaitPausedHeartbeat(Center center) throws Exception {
        var field = Pattern.compile("\\blastHeartbeatAt=([^\\s]+)");
        var initial = field.matcher(center.command("list"));
        assertTrue(initial.find(), "Missing heartbeat timestamp");
        center.await("list", rows -> {
            var current = field.matcher(rows);
            return rows.contains("PAUSED") && current.find() && !initial.group(1).equals(current.group(1));
        }, "heartbeat during pause");
    }

    private static long samples(String rows) {
        return rows.lines().filter(PackagedCpuTest::sample).count();
    }

    private static boolean fresh(String rows) {
        return rows.contains("FRESH") && sample(rows);
    }

    private static boolean sample(String rows) {
        var match = CPU.matcher(rows);
        return match.find() && Double.parseDouble(match.group(1)) <= 100;
    }

    private ProcessBuilder launch(String... args) {
        return new ProcessBuilder(args).directory(temp.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
    }

    private Path generateCertificate() throws Exception {
        Path store = temp.resolve("test.p12");
        var builder = launch(BIN.resolve("keytool.exe").toString(), "-genkeypair", "-alias", "test",
                "-keyalg", "EC", "-storetype", "PKCS12", "-keystore", store.toString(),
                "-storepass:env", "TEST_PASSWORD", "-dname", "CN=test", "-ext", "SAN=IP:127.0.0.1", "-validity", "1");
        builder.environment().put("TEST_PASSWORD", password);
        var tool = builder.redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(tool.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, tool.exitValue());
        } finally {
            stop(tool);
        }
        var keys = KeyStore.getInstance(store.toFile(), password.toCharArray());
        return Files.write(temp.resolve("test.cer"), keys.getCertificate("test").getEncoded());
    }

    private static void stop(Process process) throws InterruptedException {
        if (process.isAlive()) {
            process.destroyForcibly();
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        }
    }

    private final class Center implements AutoCloseable {
        private final Process process;
        private final LinkedBlockingQueue<String> output = new LinkedBlockingQueue<>(256);

        Center(int port) throws IOException {
            Path jar = ROOT.resolve("center/target/nodesight-center.jar");
            assertTrue(Files.isRegularFile(jar), "Build center first");
            var builder = launch(BIN.resolve("java.exe").toString(), "-jar", jar.toString(),
                    "serve", "center", "test.p12", Integer.toString(port));
            builder.environment().put("NODESIGHT_TLS_PASSWORD", password);
            process = builder.start();
            Thread.startVirtualThread(() -> {
                try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = reader.readLine()) != null && output.offer(line)) {
                        // 控制台内容仅在内存中供断言使用。
                    }
                } catch (IOException ignored) {
                    // 进程退出时流可能关闭。
                }
            });
        }

        String line() throws InterruptedException {
            String value = output.poll(10, TimeUnit.SECONDS);
            assertNotNull(value, "Center output timeout");
            return value;
        }

        String command(String command) throws Exception {
            // 用 help 分隔多行响应，不依赖字段顺序和行数。
            var writer = process.outputWriter(StandardCharsets.UTF_8);
            writer.write(command + "\nhelp\n");
            writer.flush();
            var result = new StringBuilder();
            for (String row = line(); !(row.contains("issue") && row.contains("quit")); row = line()) {
                result.append(row).append('\n');
            }
            return result.toString();
        }

        void await(String command, Predicate<String> condition, String stage) throws Exception {
            long start = System.nanoTime();
            do {
                if (condition.test(command(command))) {
                    return;
                }
                Thread.sleep(250);
            } while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(22));
            fail("Timeout at " + stage);
        }

        void change(String action, String device) throws Exception {
            assertTrue(command(action + " " + device).contains("ok " + action), "State change failed");
        }

        void quit() throws Exception {
            var writer = process.outputWriter(StandardCharsets.UTF_8);
            writer.write("quit\n");
            writer.flush();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        }

        @Override
        public void close() throws InterruptedException {
            stop(process);
        }
    }
}
