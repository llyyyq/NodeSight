package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.sql.Driver;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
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
        Path certificate = generateCertificate();
        Process agent = null;
        String id;
        int port;
        Map<Key, Boolean> beforeRestart;
        try {
            try (var center = new Center(0)) {
                String url = center.line();
                port = Binding.target(url).getPort();
                id = bind(center, url, certificate);
                agent = runAgent();
                center.await("list", row -> row.contains(id) && row.contains("ONLINE"), "first heartbeat");
                String history = "history " + id + " 15";
                assertFalse(center.command(history).contains("error invalid command"),
                        "HTTPS binding and first WSS heartbeat passed, center lacks history");
                center.await("list", PackagedCpuTest::fresh, "first CPU");
                center.await(history, PackagedCpuTest::sample, "CPU history");
                center.change("pause", id);
                var paused = history(center.command(history));
                assertFalse(paused.isEmpty(), "Missing pause baseline");
                center.await("list", row -> row.contains("PAUSED"), "pause");
                for (int i = 0; i < 2; i++) {
                    awaitPausedHeartbeat(center);
                    assertTrue(history(center.command(history)).keySet().equals(paused.keySet()),
                            "History changed during pause");
                }
                center.change("resume", id);
                center.await(history, rows -> history(rows).size() > paused.size(), "new CPU after resume");
                center.await("list", PackagedCpuTest::fresh, "fresh after resume");
                beforeRestart = history(center.command(history));
                center.quit();
            }
            try (var center = new Center(port)) {
                assertTrue(port == Binding.target(center.line()).getPort());
                center.await("list", row -> row.contains(id) && row.contains("ONLINE") && fresh(row), "reconnect");
                center.await("history " + id + " 15", rows -> restarted(beforeRestart, history(rows)),
                        "retained history and new session gap");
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

    private String bind(Center center, String url, Path certificate) throws Exception {
        return bind(center, url, certificate, false);
    }

    private String bind(Center center, String url, Path certificate, boolean memory) throws Exception {
        Path data = temp.resolve("agent");
        // 仅用测试输入替代交互终端，仍走实际兑换和凭据落盘。
        Agent.bind(data, url, certificate, "windows", memory, () -> "YES", () -> {
            try {
                var code = Pattern.compile("\\bcode=(\\S+)").matcher(center.command("issue cpu-test"));
                assertTrue(code.find(), "Invitation not issued");
                return code.group(1).toCharArray();
            } catch (Exception failure) {
                throw new AssertionError("Invitation unavailable");
            }
        });
        return Binding.load(data).deviceId();
    }

    private Process runAgent() throws IOException {
        Path jar = ROOT.resolve("agent/windows/target/nodesight-agent-windows.jar");
        assertTrue(Files.isRegularFile(jar), "Build Windows agent first");
        return launch(BIN.resolve("java.exe").toString(), "-jar", jar.toString(), "run", "agent")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    @Test
    @Timeout(75)
    void shortPauseRequiresFullInterval() throws Exception {
        var cert = generateCertificate();
        try (var center = new Center(0)) {
            String id = bind(center, center.line(), cert);
            Process agent = runAgent();
            try {
                String query = "history " + id + " 15";
                center.await("list", PackagedCpuTest::fresh, "first CPU");
                center.change("pause", id);
                var baseline = history(center.command(query));
                assertEquals(1, baseline.size());
                var prior = baseline.keySet().iterator().next();
                Thread.sleep(1000);
                Instant resume = Instant.now();
                center.change("resume", id);
                assertEquals("STALE", field(center.command("list"), "metricStatus"));
                center.await(query, rows -> {
                    var keys = history(rows).keySet();
                    assertTrue(keys.contains(prior));
                    for (var row : rows.lines().filter(r -> r.contains("sessionId=")).toList()) {
                        String seq = field(row, "sequence");
                        assertTrue(prior.session().equals(field(row, "sessionId")), "Unexpected takeover");
                        if (!seq.equals(prior.sequence())) {
                            assertTrue(Long.parseLong(seq) > Long.parseLong(prior.sequence()));
                            assertEquals("true", field(row, "gap"), "Missing permission boundary");
                            var elapsed = Duration.between(resume, Instant.parse(field(row, "sampledAt")));
                            assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) >= 0,
                                    () -> "Sample too early after resume (ms): " + elapsed.toMillis());
                            if (sample(row)) {
                                return true;
                            }
                        }
                    }
                    return false;
                }, "post-resume CPU");
            } finally {
                stop(agent);
            }
        }
    }

    @Test
    @Timeout(75)
    void firstHeartbeatWriteFailureRetries() throws Exception {
        var cert = generateCertificate();
        try (var center = new Center(0); var loader = centerLibraries()) {
            String id = bind(center, center.line(), cert);
            var driver = (Driver) loader.loadClass("org.sqlite.JDBC").getConstructor().newInstance();
            String db = "jdbc:sqlite:" + temp.resolve("center/nodesight.db");
            try (var connection = driver.connect(db, new java.util.Properties());
                 var sql = connection.createStatement()) {
                sql.execute("PRAGMA busy_timeout=1500");
                sql.execute("CREATE TABLE attempts (hit INTEGER)");
                // FAIL 保留触发器已写的标记，同时拒绝这次心跳更新。
                sql.execute("""
                        CREATE TRIGGER fail_first BEFORE UPDATE OF last_heartbeat ON devices
                        WHEN OLD.last_heartbeat IS NULL BEGIN
                            INSERT INTO attempts VALUES (1);
                            SELECT RAISE(FAIL, 'temporary failure');
                        END
                        """);
                Process agent = runAgent();
                try {
                    center.await("list", row -> {
                        assertTrue(row.contains(id) && row.contains("lastHeartbeatAt=-")
                                && !row.contains("ONLINE"), "Failed heartbeat marked online");
                        try (var result = sql.executeQuery("SELECT 1 FROM attempts LIMIT 1")) {
                            return result.next();
                        } catch (java.sql.SQLException failure) {
                            throw new AssertionError("Cannot check fault marker");
                        }
                    }, "first write fault");
                    assertTrue(center.command("list").contains("heartbeatStatus=WAITING_FOR_HEARTBEAT"));
                    sql.execute("DROP TRIGGER fail_first");
                    assertFalse(agent.waitFor(2, TimeUnit.SECONDS),
                            "First heartbeat write failed, stayed offline, but agent exited instead of retrying");
                    center.await("list", row -> row.contains("ONLINE") && fresh(row), "automatic recovery");
                    assertTrue(agent.isAlive());
                    center.change("revoke", id);
                    assertTrue(agent.waitFor(12, TimeUnit.SECONDS));
                    assertEquals(1, agent.exitValue());
                } finally {
                    stop(agent);
                }
            }
        }
    }

    private URLClassLoader centerLibraries() throws IOException {
        var urls = new java.util.ArrayList<URL>();
        try (var jars = Files.newDirectoryStream(ROOT.resolve("center/target/lib"), "*.jar")) {
            for (var jar : jars) {
                urls.add(jar.toUri().toURL());
            }
        }
        return new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
    }

    @Test
    @Timeout(100)
    @EnabledIfSystemProperty(named = "nodesight.packagedMemory", matches = "true")
    void jointMemoryLifecycle() throws Exception {
        var cert = generateCertificate();
        try (var center = new Center(0)) {
            String id = bind(center, center.line(), cert, true);
            Process agent = runAgent();
            try {
                String query = "history " + id + " 15";
                center.await("list", PackagedCpuTest::jointFresh, "joint CPU and memory");
                var first = center.command(query);
                assertTrue(first.lines().anyMatch(PackagedCpuTest::jointSample));
                center.change("pause", id);
                var paused = history(center.command(query));
                awaitPausedHeartbeat(center);
                assertTrue(paused.keySet().equals(history(center.command(query)).keySet()));
                center.change("resume", id);
                assertTrue("STALE".equals(field(center.command("list"), "memoryStatus")));
                center.await(query, rows -> rows.lines().filter(PackagedCpuTest::jointSample).anyMatch(row -> {
                    var key = new Key(field(row, "sessionId"), field(row, "sequence"));
                    return !paused.containsKey(key) && "true".equals(field(row, "memoryGap"))
                            && "true".equals(field(row, "gap"));
                }), "joint sample after resume");
                center.await("list", PackagedCpuTest::jointFresh, "recovered memory");
                center.change("revoke", id);
                assertTrue(agent.waitFor(12, TimeUnit.SECONDS));
                assertEquals(1, agent.exitValue());
            } finally {
                stop(agent);
            }
        }
    }

    private static boolean jointFresh(String rows) {
        return fresh(rows) && "FRESH".equals(field(rows, "memoryStatus"))
                && !"-".equals(field(rows, "lastMemoryAt")) && jointSample(rows);
    }

    private static boolean jointSample(String row) {
        if (!sample(row)) {
            return false;
        }
        try {
            long total = Long.parseLong(field(row, "memoryTotalBytes"));
            long available = Long.parseLong(field(row, "memoryAvailableBytes"));
            double used = Double.parseDouble(field(row, "memoryUsedPercent"));
            return total > 0 && available >= 0 && available <= total
                    && Math.abs(used - (total - available) / (double) total * 100) <= 0.01;
        } catch (NumberFormatException missing) {
            return false;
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

    private record Key(String session, String sequence) {}

    private static String field(String row, String name) {
        var match = Pattern.compile("(?:^|\\s)" + name + "=(\\S+)").matcher(row);
        assertTrue(match.find(), "Missing history field " + name);
        return match.group(1);
    }

    private static Map<Key, Boolean> history(String response) {
        var points = new HashMap<Key, Boolean>();
        String count = field(response, "samples");
        for (String row : response.lines().toList()) {
            assertFalse(row.stripLeading().startsWith("error"), "History query failed");
            if (row.contains("sessionId=")) {
                var key = new Key(field(row, "sessionId"), field(row, "sequence"));
                assertTrue(key.sequence().matches("[1-9][0-9]*"), "Invalid sequence");
                assertNull(points.put(key, "true".equals(field(row, "gap"))), "Duplicate history key");
            }
        }
        assertTrue(count.equals(Integer.toString(points.size())), "Incomplete history response");
        return points;
    }

    private static boolean restarted(Map<Key, Boolean> old, Map<Key, Boolean> current) {
        return current.keySet().containsAll(old.keySet()) && current.keySet().stream()
                .anyMatch(key -> key.sequence().equals("1") && current.get(key)
                        && old.keySet().stream().noneMatch(previous -> previous.session().equals(key.session())));
    }

    @Test
    void historyEvidence() {
        String first = "sequence=1 gap=false sessionId=a\n";
        String missing = "sessionId=a missing=NO_INTERVAL sequence=2 gap=false\n";
        String next = "gap=true sequence=1 sessionId=b\n";
        var old = history("samples=1\n" + first);
        assertFalse(old.keySet().equals(history("samples=2\n" + first + missing).keySet()));
        for (String bad : new String[]{"", "error storage unavailable", "samples=1", "samples=0\nerror"}) {
            assertThrows(AssertionError.class, () -> history(bad));
        }
        assertFalse(restarted(old, history("samples=1\n" + next)));
        assertFalse(restarted(old, history("samples=2\n" + first + missing)));
        String both = "samples=2\n" + first + next;
        assertFalse(restarted(old, history(both.replace("gap=true", "gap=false"))));
        assertFalse(restarted(old, history(both.replace("sequence=1 sessionId=b", "sequence=2 sessionId=b"))));
        assertTrue(restarted(old, history(both)));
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
