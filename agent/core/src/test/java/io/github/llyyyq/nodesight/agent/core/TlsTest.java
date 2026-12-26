package io.github.llyyyq.nodesight.agent.core;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TlsTest {
    @Test
    void d01ChecksIpRejectsRedirectAndStopsOnUnauthorized(@TempDir Path dir) throws Exception {
        String password = UUID.randomUUID().toString();
        Path file = dir.resolve("test.p12");
        var tool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        var builder = new ProcessBuilder(tool, "-genkeypair", "-alias", "test", "-keyalg", "EC",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass:env", "TEST_PASSWORD",
                "-dname", "CN=test", "-ext", "SAN=IP:127.0.0.1", "-validity", "1");
        builder.environment().put("TEST_PASSWORD", password);
        var process = builder.start();
        assertTrue(process.waitFor(20, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
        var keys = KeyStore.getInstance(file.toFile(), password.toCharArray());
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password.toCharArray());
        var tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
        var server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().add("Location", "/redirect");
                exchange.sendResponseHeaders(exchange.getRequestURI().getPath().equals("/") ? 302 : 401, -1);
            }
        });
        String id = UUID.randomUUID().toString();
        var requests = new java.util.concurrent.LinkedBlockingQueue<String>();
        server.createContext("/api/v1/devices/bind", exchange -> {
            try (exchange) {
                if (!"Bearer temporary".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                requests.add(Protocol.JSON.readTree(exchange.getRequestBody()).path("capabilities").toString());
                byte[] body = Protocol.JSON.createObjectNode().put("deviceId", id)
                        .put("credential", "dummy").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(201, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try (var client = Agent.client(keys.getCertificate("test").getEncoded())) {
            String target = "https://127.0.0.1:" + server.getAddress().getPort();
            var request = HttpRequest.newBuilder(URI.create(target)).timeout(Duration.ofSeconds(5)).build();
            assertEquals(302, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            var wrong = HttpRequest.newBuilder(URI.create(target.replace("127.0.0.1", "localhost"))).build();
            assertThrows(SSLHandshakeException.class, () -> client.send(wrong, HttpResponse.BodyHandlers.discarding()));
            Path cert = Files.write(dir.resolve("test.cer"), keys.getCertificate("test").getEncoded());
            Agent.bind(dir, target, cert, "linux", () -> "NO", () -> fail("Read code before consent"));
            assertFalse(Files.exists(Binding.destination(dir)));
            char[] code = "temporary".toCharArray();
            Agent.bind(dir, target, cert, "linux", () -> "YES", () -> code);
            assertArrayEquals(new char[code.length], code);
            var binding = Binding.load(dir);
            assertEquals(id, binding.deviceId());
            assertEquals("[\"cpu\"]", requests.remove());
            assertEquals(Binding.CPU, binding.capabilities());
            var joint = dir.resolve("joint");
            Agent.bind(joint, target, cert, "windows", true, () -> "NO", () -> fail("Missing consent"));
            assertFalse(Files.exists(Binding.destination(joint)));
            Agent.bind(joint, target, cert, "windows", true, () -> "YES", () -> "temporary".toCharArray());
            assertEquals("[\"cpu\",\"memory\"]", requests.remove());
            assertEquals(Binding.CPU_MEMORY, Binding.load(joint).capabilities());
            assertThrows(java.io.IOException.class, () -> Agent.bind(dir, target, cert, "linux",
                    () -> "YES", () -> fail("Read code despite existing binding")));
            var channel = new Channel(client, binding, new CpuSampler(() -> fail()), new MemorySampler(() -> fail()));
            assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> assertThrows(java.io.IOException.class, channel::run));
        } finally {
            server.stop(0);
        }
    }
}
