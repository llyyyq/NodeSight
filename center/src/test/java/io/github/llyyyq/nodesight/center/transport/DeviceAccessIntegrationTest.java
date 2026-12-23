package io.github.llyyyq.nodesight.center.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llyyyq.nodesight.center.device.DeviceAccess.Registration;
import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import io.github.llyyyq.nodesight.center.device.HeartbeatStatus;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeviceAccessIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static TestCertificate certificate;

    @BeforeAll
    static void generate(@TempDir Path directory) throws Exception {
        certificate = TestCertificate.create(directory);
    }

    @Test
    void invalidKeyStoreLeavesNoListenerOrServerThreads(@TempDir Path directory) throws Exception {
        var malformed = Files.writeString(directory.resolve("invalid.p12"), "invalid");
        try (var registry = DeviceRegistry.open(directory.resolve("devices.db"))) {
            assertStartupRejected(registry, certificate.keyStore(), "incorrect");
            assertStartupRejected(registry, malformed, certificate.password());
        }
    }

    private void assertStartupRejected(DeviceRegistry registry, Path keyStore, String password) throws Exception {
        var loopback = InetAddress.getByName("127.0.0.1");
        int port;
        try (var probe = new ServerSocket(0, 1, loopback)) {
            port = probe.getLocalPort();
        }
        var before = Thread.getAllStackTraces().keySet();
        assertThrows(RuntimeException.class, () -> {
            try (var ignored = DeviceServer.start(registry, keyStore, password, port)) {
                // 即使错误配置意外启动也要释放监听端口。
            }
        });
        try (var probe = new ServerSocket(port, 1, loopback)) {
            assertEquals(port, probe.getLocalPort());
        }
        for (var entry : Thread.getAllStackTraces().entrySet()) {
            var thread = entry.getKey();
            boolean serverThread = Arrays.stream(entry.getValue()).map(StackTraceElement::getClassName)
                    .anyMatch(name -> name.startsWith("org.eclipse.jetty.") || name.startsWith("io.javalin."));
            if (!before.contains(thread) && serverThread) {
                thread.join(Duration.ofSeconds(2));
                assertFalse(thread.isAlive(), thread.getName());
            }
        }
    }

    @Test
    void d01AndD03FailedUpgradesLeaveBothSameNameDevicesOnline(@TempDir Path directory) throws Exception {
        try (var registry = DeviceRegistry.open(directory.resolve("devices.db"));
             var client = certificate.client();
             var server = start(registry)) {
            var network = new Network(client, server.port());
            var first = network.bind(registry.issue("host").code());
            var second = network.bind(registry.issue("host").code());
            assertNotEquals(first.deviceId(), second.deviceId());
            assertFalse(first.credential().equals(second.credential()));
            var original = network.connect(first);
            var other = network.connect(second);

            network.reject(network.headers(first), "?unexpected=1", 403);
            network.reject(network.headers(first).header("Origin", "https://example.org"), "", 403);
            network.reject(network.headers(first).header("X-Device-Id", second.deviceId()), "", 401);
            network.reject(network.headers(first).header("Authorization", "Bearer " + second.credential()), "", 401);
            network.reject(network.headers(new Registration(first.deviceId(), "invalid")), "", 401);
            network.reject(network.headers(new Registration(second.deviceId(), first.credential())), "", 401);

            original.heartbeat("ACTIVE");
            other.heartbeat("ACTIVE");
            var devices = registry.devices();
            assertEquals(2, devices.size());
            assertTrue(devices.stream().allMatch(device -> device.alias().equals("host")
                    && device.heartbeatStatus() == HeartbeatStatus.ONLINE));
        }
    }

    @Test
    void d03AndD04TakeoverPauseResumeAndRevocationAcrossRestart(@TempDir Path directory) throws Exception {
        var database = directory.resolve("devices.db");
        Registration device;
        Registration revoked;
        try (var registry = DeviceRegistry.open(database);
             var client = certificate.client();
             var server = start(registry)) {
            var network = new Network(client, server.port());
            device = network.bind(registry.issue("keep").code());
            revoked = network.bind(registry.issue("retire").code());
            var original = network.connect(device);
            var replacement = network.connect(device);
            original.peer().expectClosed();
            assertNotEquals(original.sessionId(), replacement.sessionId());
            replacement.heartbeat("ACTIVE");
            assertTrue(registry.pause(device.deviceId()));
            replacement.heartbeat("PAUSED");

            var retiring = network.connect(revoked);
            retiring.heartbeat("ACTIVE");
            assertTrue(registry.revoke(revoked.deviceId()));
            retiring.peer().expectClosed();
            network.reject(network.headers(revoked), "", 401);
            replacement.heartbeat("PAUSED");
        }
        try (var registry = DeviceRegistry.open(database);
             var client = certificate.client();
             var server = start(registry)) {
            var network = new Network(client, server.port());
            network.reject(network.headers(revoked), "", 401);
            var live = network.connect(device);
            live.heartbeat("PAUSED");
            assertTrue(registry.resume(device.deviceId()));
            live.heartbeat("ACTIVE");
        }
    }

    private static DeviceServer start(DeviceRegistry registry) {
        return DeviceServer.start(registry, certificate.keyStore(), certificate.password(), 0);
    }

    private record Network(HttpClient client, int port) {
        Registration bind(String code) throws Exception {
            var request = HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + port + "/api/v1/devices/bind"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer " + code)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""
                            {"platform":"linux","capabilities":["cpu"]}
                            """)).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(201, response.statusCode());
            return JSON.readValue(response.body(), Registration.class);
        }

        WebSocket.Builder headers(Registration device) {
            return client.newWebSocketBuilder().header("X-Device-Id", device.deviceId())
                    .header("Authorization", "Bearer " + device.credential());
        }

        URI endpoint(String query) {
            return URI.create("wss://127.0.0.1:" + port + "/api/v1/devices/session" + query);
        }

        void reject(WebSocket.Builder builder, String query, int status) {
            var error = assertThrows(ExecutionException.class,
                    () -> builder.buildAsync(endpoint(query), new WebSocketPeer()).get(5, TimeUnit.SECONDS));
            var handshake = assertInstanceOf(WebSocketHandshakeException.class, error.getCause());
            assertEquals(status, handshake.getResponse().statusCode());
        }

        Connection connect(Registration device) throws Exception {
            var peer = new WebSocketPeer();
            peer.socket = headers(device).buildAsync(endpoint(""), peer).get(5, TimeUnit.SECONDS);
            var message = peer.read();
            assertEquals("connected", message.path("type").asText());
            assertEquals(device.deviceId(), message.path("deviceId").asText());
            return new Connection(peer, device.deviceId(), UUID.fromString(message.path("sessionId").asText()));
        }
    }

    private record Connection(WebSocketPeer peer, String deviceId, UUID sessionId) {
        void heartbeat(String expected) throws Exception {
            peer.send(JSON.writeValueAsString(Map.of("type", "heartbeat", "deviceId", deviceId,
                    "sessionId", sessionId)));
            var response = peer.read();
            assertEquals("heartbeatAck", response.path("type").asText());
            assertEquals(expected, response.path("state").asText());
        }
    }
}
