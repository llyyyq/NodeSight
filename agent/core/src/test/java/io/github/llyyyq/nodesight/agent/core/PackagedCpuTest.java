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
                center.await("list", rows -> fresh(rows, id), "first CPU");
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
                center.await("list", rows -> fresh(rows, id), "fresh after resume");
                beforeRestart = history(center.command(history));
                center.quit();
            }
            try (var center = new Center(port)) {
                assertTrue(port == Binding.target(center.line()).getPort());
                center.await("list", rows -> fresh(rows, id), "reconnect");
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
                center.await("list", rows -> fresh(rows, id), "first CPU");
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
                    center.await("list", rows -> fresh(rows, id), "automatic recovery");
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
                center.await("list", rows -> jointStatus(rows, id, "FRESH"), "joint CPU and memory");
                var first = center.command(query);
                assertTrue(first.lines().anyMatch(PackagedCpuTest::jointSample));
                center.change("pause", id);
                var paused = history(center.command(query));
                awaitPausedHeartbeat(center);
                assertTrue(paused.keySet().equals(history(center.command(query)).keySet()));
                Instant resume = Instant.now();
                center.change("resume", id);
                assertTrue(jointStatus(center.command("list"), id, "STALE"));
                center.await(query, rows -> resumedJoint(paused, resume, rows), "first joint sample after resume");
                center.await("list", rows -> jointStatus(rows, id, "FRESH"), "recovered memory");
                center.change("revoke", id);
                assertTrue(agent.waitFor(12, TimeUnit.SECONDS));
                assertEquals(1, agent.exitValue());
            } finally {
                stop(agent);
            }
        }
    }

    private static boolean jointStatus(String rows, String id, String status) {
        return rows.lines().anyMatch(row -> id.equals(value(row, "deviceId"))
                && "ACTIVE".equals(value(row, "state")) && "ONLINE".equals(value(row, "heartbeatStatus"))
                && status.equals(value(row, "metricStatus")) && status.equals(value(row, "memoryStatus"))
                && timestamp(row, "lastHeartbeatAt") && timestamp(row, "lastMetricAt")
                && timestamp(row, "lastMemoryAt") && jointSample(row));
    }

    private static boolean timestamp(String row, String name) {
        try {
            Instant.parse(value(row, name));
            return true;
        } catch (java.time.format.DateTimeParseException invalid) {
            return false;
        }
    }

    private static boolean resumedJoint(Map<Key, Boolean> paused, Instant resume, String rows) {
        var keys = history(rows).keySet();
        if (paused.isEmpty() || !keys.containsAll(paused.keySet())) {
            return false;
        }
        String session = paused.keySet().iterator().next().session();
        if (keys.stream().anyMatch(key -> !session.equals(key.session()))) {
            return false;
        }
        long last = paused.keySet().stream().mapToLong(key -> Long.parseLong(key.sequence())).max().orElseThrow();
        // 先取首个新增序号，再校验数值和缺口，不能跳过缺失点。
        var first = rows.lines().filter(row -> row.contains("sessionId="))
                .filter(row -> !paused.containsKey(new Key(session, field(row, "sequence"))))
                .min(java.util.Comparator.comparingLong(row -> Long.parseLong(field(row, "sequence"))));
        return first.filter(row -> Long.parseLong(field(row, "sequence")) > last
                && !Instant.parse(field(row, "sampledAt")).isBefore(resume.plusSeconds(5))
                && "true".equals(field(row, "gap")) && "true".equals(field(row, "memoryGap"))
                && jointSample(row)).isPresent();
    }

    private static boolean jointSample(String row) {
        try {
            double cpu = Double.parseDouble(value(row, "cpuPercent"));
            long total = Long.parseLong(value(row, "memoryTotalBytes"));
            long available = Long.parseLong(value(row, "memoryAvailableBytes"));
            double used = Double.parseDouble(value(row, "memoryUsedPercent"));
            return cpu >= 0 && cpu <= 100 && used >= 0 && used <= 100
                    && total > 0 && available >= 0 && available <= total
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

    private static String value(String row, String name) {
        var match = Pattern.compile("(?:^|\\s)" + name + "=(\\S+)").matcher(row);
        return match.find() ? match.group(1) : "";
    }

    private static String field(String row, String name) {
        String result = value(row, name);
        assertFalse(result.isEmpty(), "Missing history field " + name);
        return result;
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

    @Test
    void jointEvidence() {
        String values = " cpuPercent=0 memoryTotalBytes=8 memoryAvailableBytes=2 memoryUsedPercent=75";
        String time = "2026-12-26T00:00:00Z";
        String row = "deviceId=a state=ACTIVE heartbeatStatus=ONLINE metricStatus=FRESH memoryStatus=FRESH"
                + " lastHeartbeatAt=" + time + " lastMetricAt=" + time + " lastMemoryAt=" + time + values;
        assertTrue(jointStatus(row, "a", "FRESH"));
        assertTrue(jointStatus(row.replace("FRESH", "STALE"), "a", "STALE"));
        for (String name : new String[]{"metricStatus", "memoryStatus"}) {
            String mixed = row.replace(name + "=FRESH", name + "=STALE");
            assertFalse(jointStatus(mixed, "a", "FRESH"));
            assertFalse(jointStatus(mixed, "a", "STALE"));
            assertFalse(jointStatus(mixed + "\n" + row.replace("deviceId=a", "deviceId=b"), "a", "FRESH"));
        }
        assertFalse(jointStatus(row.replace("ONLINE", "OFFLINE"), "a", "FRESH"));
        assertFalse(jointStatus(row.replace(" cpuPercent", "\ncpuPercent"), "a", "FRESH"));
        assertFalse(jointStatus(row.replace("cpuPercent=0", "cpuPercent=101"), "a", "FRESH"));
        assertFalse(jointStatus(row.replace("cpuPercent=0", "cpuPercent=- cpu=0"), "a", "FRESH"));
        assertFalse(jointStatus(row.replace("Percent=75", "Percent=25"), "a", "FRESH"));
        for (String name : new String[]{"lastHeartbeatAt", "lastMetricAt", "lastMemoryAt"}) {
            assertFalse(jointStatus(row.replace(name + "=" + time, name + "=-"), "a", "FRESH"));
        }

        String old = "sessionId=a sequence=2 gap=false\n";
        var paused = history("samples=1\n" + old);
        Instant resume = Instant.parse(time);
        Instant boundary = resume.plusSeconds(5);
        String next = "sessionId=a sequence=3 gap=true memoryGap=true sampledAt=" + boundary + values + "\n";
        String both = "samples=2\n" + old + next;
        assertTrue(resumedJoint(paused, resume, both));
        assertFalse(resumedJoint(paused, resume, both.replace("sessionId=a sequence=3", "sessionId=b sequence=3")));
        assertFalse(resumedJoint(paused, resume, both.replace("sequence=3", "sequence=1")));
        String later = next.replace("sequence=3", "sequence=4")
                .replace(boundary.toString(), resume.plusSeconds(10).toString());
        String early = next.replace(boundary.toString(), boundary.minusNanos(1).toString());
        assertFalse(resumedJoint(paused, resume, "samples=2\n" + old + early));
        assertFalse(resumedJoint(paused, resume, "samples=3\n" + later + early + old));
        assertFalse(jointStatus(row.replace("ACTIVE", "PAUSED").replace("FRESH", "STALE"), "a", "STALE"));
        for (String bad : new String[]{next.replace("gap=true", "gap=false"),
                next.replace("memoryGap=true", "memoryGap=false"), next.replace(values, "")}) {
            assertFalse(resumedJoint(paused, resume, "samples=3\n" + later + bad + old));
        }
    }

    @Test
    void cpuEvidence() {
        String time = "2026-01-01T00:00:00Z";
        String row = "deviceId=a state=ACTIVE heartbeatStatus=ONLINE metricStatus=FRESH cpuPercent=0"
                + " lastHeartbeatAt=" + time + " lastMetricAt=" + time;
        String other = row.replace("deviceId=a", "deviceId=ab");
        String stale = row.replace("FRESH", "STALE");
        assertTrue(fresh(other + "\n" + row, "a"));
        assertTrue(fresh(row.replace("Percent=0", "Percent=100.0"), "a"));
        assertAll(
                () -> assertFalse(fresh(stale + " memoryStatus=FRESH", "a")),
                () -> assertFalse(fresh(stale + "\n" + other, "a")),
                () -> assertFalse(fresh(other, "a")),
                () -> assertFalse(fresh(row.replace(" cpuPercent", "\ncpuPercent"), "a")));
        for (String bad : new String[]{"PAUSED", "INACTIVE"}) {
            assertFalse(fresh(row.replace("ACTIVE", bad), "a"));
        }
        assertFalse(fresh(row.replace(" cpuPercent=0", "") + " alias=test cpuPercent=0", "a"));
        assertFalse(fresh(row.replace("ONLINE", "OFFLINE"), "a"));
        assertFalse(fresh(row.replace("FRESH", "NOT_FRESH"), "a"));
        for (String field : new String[]{"", "cpu=0", "cpuPercent=-", "cpuPercent=-1", "cpuPercent=101",
                "cpuPercent=NaN", "cpuPercent=Infinity", "cpuPercent=1x", "othercpuPercent=0"}) {
            assertFalse(fresh(row.replace("cpuPercent=0", field), "a"));
        }
        for (String name : new String[]{"lastHeartbeatAt", "lastMetricAt"}) {
            assertFalse(fresh(row.replace(name + "=" + time, name + "=-"), "a"));
        }
    }

    private static boolean fresh(String rows, String id) {
        return rows.lines().map(row -> row.split(" alias=", 2)[0])
                .anyMatch(row -> id.equals(value(row, "deviceId"))
                        && "ACTIVE".equals(value(row, "state")) && "ONLINE".equals(value(row, "heartbeatStatus"))
                        && "FRESH".equals(value(row, "metricStatus"))
                        && timestamp(row, "lastHeartbeatAt") && timestamp(row, "lastMetricAt")
                        && validCpu(value(row, "cpuPercent")));
    }

    private static boolean validCpu(String text) {
        return text.matches("[0-9]+(?:\\.[0-9]+)?(?:[Ee][+-]?[0-9]+)?") && Double.parseDouble(text) <= 100;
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

    @Test
    void centerCloseEvidence() throws Exception {
        class Probe extends Process {
            final java.io.ByteArrayOutputStream input = new java.io.ByteArrayOutputStream();
            boolean alive = true;
            boolean forced;
            boolean timeout;
            int exitCode;

            public java.io.OutputStream getOutputStream() { return input; }
            public java.io.InputStream getInputStream() { throw new UnsupportedOperationException(); }
            public java.io.InputStream getErrorStream() { throw new UnsupportedOperationException(); }
            public int waitFor() { throw new UnsupportedOperationException(); }
            public int exitValue() {
                if (alive) {
                    throw new IllegalThreadStateException();
                }
                return exitCode;
            }
            public void destroy() { forced = true; }
            public boolean waitFor(long limit, TimeUnit unit) {
                assertTrue(limit > 0 && unit.toSeconds(limit) <= 10);
                alive = !forced && timeout;
                return !alive;
            }
        }

        var crashed = new Probe();
        crashed.alive = false;
        crashed.exitCode = 7;
        assertThrows(AssertionError.class, () -> new Center(crashed).quit());

        var automatic = new Center(crashed);
        assertThrows(AssertionError.class, automatic::close);
        automatic.close();
        crashed.exitCode = 0;
        assertThrows(AssertionError.class, () -> new Center(crashed).quit());
        assertEquals(0, crashed.input.size());

        var failed = new Probe();
        failed.exitCode = 7;
        var abnormal = new Center(failed);
        assertThrows(AssertionError.class, abnormal::close);
        abnormal.close();
        assertEquals("quit\n", failed.input.toString(StandardCharsets.UTF_8));
        assertFalse(failed.forced);

        var explicit = new Probe();
        var stopped = new Center(explicit);
        stopped.quit();
        stopped.close();
        stopped.close();
        assertThrows(AssertionError.class, stopped::quit);
        assertEquals("quit\n", explicit.input.toString(StandardCharsets.UTF_8));
        assertFalse(explicit.forced);

        var normal = new Probe();
        var center = new Center(normal);
        center.close();
        center.close();
        assertEquals("quit\n", normal.input.toString(StandardCharsets.UTF_8));
        assertFalse(normal.forced);
        assertFalse(normal.isAlive());

        var broken = new Probe();
        broken.outputWriter(StandardCharsets.UTF_8).close();
        assertThrows(IOException.class, () -> new Center(broken).close());
        assertTrue(broken.forced);
        assertFalse(broken.isAlive());

        var stuck = new Probe();
        stuck.timeout = true;
        assertThrows(AssertionError.class, () -> new Center(stuck).close());
        assertTrue(stuck.forced);
        assertFalse(stuck.isAlive());
    }

    private final class Center implements AutoCloseable {
        private final Process process;
        private boolean reaped;
        private final LinkedBlockingQueue<String> output = new LinkedBlockingQueue<>(256);

        Center(Process process) {
            this.process = process;
        }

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

        void quit() throws IOException, InterruptedException {
            if (!process.isAlive()) {
                reaped = true;
                fail("Center exited before quit, exit code " + process.exitValue());
            }
            try {
                var writer = process.outputWriter(StandardCharsets.UTF_8);
                writer.write("quit\n");
                writer.flush();
                assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Center quit timed out");
            } catch (IOException | InterruptedException | RuntimeException | AssertionError failure) {
                try {
                    stop(process);
                    reaped = true;
                } catch (InterruptedException | RuntimeException | AssertionError cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
            reaped = true;
            assertEquals(0, process.exitValue());
        }

        @Override
        public void close() throws IOException, InterruptedException {
            if (!reaped) {
                quit();
            }
        }
    }
}
