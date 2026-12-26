package io.github.llyyyq.nodesight.agent.core;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.llyyyq.nodesight.agent.core.AgentPlatformTest.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentCliTest implements AgentConsole {
    private static HttpsServer server;
    private static Path cert;
    private static String url;
    private static final String ID = UUID.randomUUID().toString();
    private static final LinkedBlockingQueue<String> bodies = new LinkedBlockingQueue<>();
    private static final AtomicInteger sessions = new AtomicInteger();
    private static volatile Path collision;
    private static volatile boolean broken;
    @TempDir Path dir;
    private final AgentPlatformTest fake = new AgentPlatformTest();
    private final ArrayDeque<String> answers = new ArrayDeque<>();
    private final StringBuilder output = new StringBuilder();
    private Runnable onConsent = () -> {};
    private char[] code;
    private int prompts;

    @BeforeAll
    static void start(@TempDir Path temp) throws Exception {
        Path file = temp.resolve("test.p12");
        String password = UUID.randomUUID().toString();
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "test", "-keyalg", "EC", "-storetype", "PKCS12", "-keystore",
                file.toString(), "-storepass:env", "TEST_PASSWORD", "-dname", "CN=test", "-ext", "SAN=IP:127.0.0.1");
        builder.environment().put("TEST_PASSWORD", password);
        var process = builder.start();
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
        var keys = KeyStore.getInstance(file.toFile(), password.toCharArray());
        cert = Files.write(temp.resolve("test.cer"), keys.getCertificate("test").getEncoded());
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password.toCharArray());
        var tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/api/v1/devices/session", exchange -> {
            try (exchange) {
                sessions.incrementAndGet();
                exchange.sendResponseHeaders(401, -1);
            }
        });
        server.createContext("/api/v1/devices/bind", exchange -> {
            try (exchange) {
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                if (collision != null) Files.writeString(collision, "existing");
                byte[] reply = broken ? new byte[1] : Protocol.JSON.writeValueAsBytes(
                        Protocol.JSON.createObjectNode().put("deviceId", ID).put("credential", "dummy"));
                exchange.sendResponseHeaders(201, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        url = "https://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        if (server != null) server.stop(0);
    }

    public void print(String text) { output.append(text); }
    public String line() {
        prompts++;
        var answer = answers.poll();
        if ("YES".equals(answer)) onConsent.run();
        return answer;
    }
    public char[] secret() {
        assertNull(code);
        code = "temporary".toCharArray();
        return code;
    }

    private String[] args(String... flags) {
        var args = new ArrayList<>(List.of("bind", dir.toString(), url, cert.toString()));
        args.addAll(List.of(flags));
        return args.toArray(String[]::new);
    }

    private int bind(String... flags) {
        return Agent.start(args(flags), fake.platform, this);
    }

    @Test
    void canonicalRequestAndPrivateTargetsForEverySubset() throws Exception {
        var root = dir;
        var options = List.of("memory", "disk", "network", "tcp");
        for (int mask = 15; mask >= 0; mask--) {
            dir = root.resolve("case" + mask);
            var enabled = new ArrayList<>(Binding.CPU);
            var flags = new ArrayList<String>();
            for (int i = 0; i < options.size(); i++) {
                if ((mask & (1 << i)) != 0) {
                    enabled.add(options.get(i));
                    flags.addFirst("--" + options.get(i));
                }
            }
            output.setLength(0);
            prompts = 0;
            fake.systemSelections = fake.listings = fake.cardChecks = 0;
            code = null;
            if (enabled.contains("disk")) answers.add("");
            if (enabled.contains("network")) answers.add("1");
            answers.add("YES");
            assertEquals(0, bind(flags.toArray(String[]::new)));
            assertTrue(answers.isEmpty());
            assertEquals(1 + (enabled.contains("disk") ? 1 : 0) + (enabled.contains("network") ? 1 : 0), prompts);
            assertEquals(enabled.contains("disk") ? 2 : 0, fake.systemSelections);
            assertEquals(enabled.contains("network") ? 1 : 0, fake.listings);
            assertEquals(enabled.contains("network") ? 1 : 0, fake.cardChecks);
            assertTrue(fake.explicitSelections.isEmpty());
            assertEquals(enabled.contains("memory"), output.toString().contains("物理内存"));
            assertEquals(enabled.contains("disk"), output.toString().contains("选定卷"));
            assertEquals(enabled.contains("network"), output.toString().contains("字节/秒"));
            assertEquals(enabled.contains("tcp"), output.toString().contains("ESTABLISHED"));
            assertArrayEquals(new char[code.length], code);
            var body = Protocol.JSON.readTree(bodies.remove());
            assertEquals(2, body.size());
            assertEquals("linux", body.path("platform").asText());
            assertEquals(Protocol.JSON.valueToTree(enabled), body.path("capabilities"));
            var saved = STORE.load(dir);
            assertEquals(enabled, saved.binding().capabilities());
            assertEquals(enabled.contains("disk") ? fake.volume : null, saved.disk());
            assertEquals(enabled.contains("network") ? fake.card : null, saved.network());
            for (String token : List.of("epoch", "5 秒", "10 秒", "24 小时", enabled.toString())) {
                assertTrue(output.toString().contains(token));
            }
            if (enabled.contains("network")) {
                assertTrue(output.indexOf("alpha") >= 0 && output.indexOf("alpha") < output.indexOf("beta"));
                assertFalse(output.toString().contains(fake.card.key()));
            }
            assertFalse(output.toString().contains("temporary"));
            assertFalse(output.toString().contains("dummy"));
            if (mask == 15) {
                var run = new String[]{"run", dir.toString()};
                int previous = sessions.get();
                assertEquals(1, Agent.start(run, "linux", fake.platform.cpu(), fake.platform.memory()));
                assertEquals(previous, sessions.get());
                assertEquals(1, Agent.start(run, fake.platform));
                assertEquals(previous + 1, sessions.get());
                assertEquals(1, fake.volumes);
                assertEquals(1, fake.cards);
            }
        }
    }

    @Test
    void runRejectsInvalidCertificateBeforeOpeningTargets() throws Exception {
        var binding = new Binding(url, "test", ID, "dummy", List.of("cpu", "disk", "network"));
        STORE.save(dir, binding, fake.volume, fake.card);
        int previous = sessions.get();
        assertEquals(1, Agent.start(new String[]{"run", dir.toString()}, fake.platform, null));
        assertEquals(previous, sessions.get());
        assertEquals(0, fake.volumes);
        assertEquals(0, fake.cards);
    }

    @Test
    void syntaxAndBuildChecksPrecedePrompts() throws Exception {
        assertEquals(2, bind("--tcp", "--tcp"));
        assertEquals(2, bind("--unknown"));
        assertEquals(2, bind("extra"));
        assertEquals(2, Agent.start(new String[]{"run", "dir", "--memory"}, fake.platform, this));
        assertEquals(1, Agent.start(args(), fake.platform, null));
        var limited = new AgentPlatform<>("linux", STORE, fake.platform.cpu(), null, null, null, null);
        assertEquals(1, Agent.start(args("--disk"), limited, this));
        var wrong = args("--network");
        wrong[2] = "http://127.0.0.1:1";
        assertEquals(1, Agent.start(wrong, fake.platform, this));
        wrong = args("--disk");
        wrong[3] = Files.writeString(dir.resolve("bad.cer"), "invalid").toString();
        assertEquals(1, Agent.start(wrong, fake.platform, this));
        Files.writeString(Binding.destination(dir), "existing");
        assertEquals(1, bind("--disk"));
        assertEquals(0, prompts);
        assertNull(code);
    }

    @Test
    void explicitChoicesAndCancellation() {
        fake.candidates = Map.of("only", fake.card);
        for (String flag : List.of("--disk", "--network")) {
            assertEquals(0, bind(flag));
            for (String input : List.of("q", "Q")) {
                answers.add(input);
                assertEquals(0, bind(flag));
            }
        }
        answers.add("");
        assertEquals(0, bind("--network"));
        for (String input : List.of("0", "2", "x", "9999999999999999999999")) {
            answers.add(input);
            assertEquals(1, bind("--network"));
        }
        answers.addAll(List.of("/data", "1", "yes"));
        assertEquals(0, bind("--network", "--disk"));
        assertTrue(answers.isEmpty());
        assertNull(code);
        assertTrue(bodies.isEmpty());
    }

    @Test
    void driftAndUnsafeNamesFailBeforeCode() {
        onConsent = () -> fake.volume = new Target("replacement");
        answers.addAll(List.of("", "YES"));
        assertEquals(1, bind("--disk"));
        onConsent = () -> fake.candidates = Map.of("alpha", new Target("replacement"));
        answers.addAll(List.of("1", "YES"));
        assertEquals(1, bind("--network"));
        fake.candidates = Map.of("unsafe\u001b[2J", fake.card);
        assertEquals(1, bind("--network"));
        assertFalse(output.toString().contains("unsafe"));
        fake.volume = new Target("unsafe\nvolume");
        answers.add("");
        assertEquals(1, bind("--disk"));
        assertFalse(output.toString().contains("unsafe"));
        fake.volume = new Target("x".repeat(65536));
        answers.addAll(List.of("", "YES"));
        assertEquals(1, bind("--disk"));
        assertNull(code);
        assertTrue(bodies.isEmpty());
    }

    @Test
    void blankAdapterNamesFailBeforeSelection() {
        for (String name : List.of("\u00a0", "\u202f", " \u00a0\u3000\u202f ", "a\u202eb", "a\ufffdb")) {
            fake.candidates = Map.of(name, fake.card);
            assertEquals(1, bind("--network"));
            assertEquals(0, prompts);
            assertNull(code);
            assertTrue(bodies.isEmpty());
        }
    }

    @Test
    void adapterNameRetainsOriginalSpacing() {
        String name = " 有线\u00a0网络 2 ";
        fake.candidates = Map.of(name, fake.card);
        answers.addAll(List.of("1", "YES"));
        assertEquals(0, bind("--network"));
        assertTrue(output.toString().contains(name));
        assertEquals(1, bodies.size());
        bodies.remove();
    }

    @Test
    void afterConsentRecheckNameNotIndex() {
        answers.addAll(List.of("/data area", "1", "YES"));
        onConsent = () -> fake.candidates = Map.of("ahead", new Target("other"), "alpha", fake.card);
        assertEquals(0, bind("--network", "--disk"));
        assertEquals(List.of("/data area", "/data area"), fake.explicitSelections);
        assertEquals(1, bodies.size());
        bodies.remove();
    }

    @Test
    void postCreationFailuresNeverRetryOrOverwrite() throws Exception {
        try {
            collision = Binding.destination(dir);
            answers.add("YES");
            assertEquals(1, bind());
            assertEquals("existing", Files.readString(collision));
            assertEquals(1, bodies.size());
            bodies.remove();
            collision = null;
            dir = dir.resolve("broken");
            broken = true;
            code = null;
            answers.add("YES");
            assertEquals(1, bind());
            assertTrue(Files.notExists(Binding.destination(dir)));
            assertEquals(1, bodies.size());
            bodies.remove();
        } finally {
            collision = null;
            broken = false;
        }
    }
}
