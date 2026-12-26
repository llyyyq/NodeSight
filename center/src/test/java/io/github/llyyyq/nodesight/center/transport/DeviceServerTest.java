package io.github.llyyyq.nodesight.center.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llyyyq.nodesight.center.device.DeviceAccess;
import io.github.llyyyq.nodesight.center.device.DeviceSessions.Session;
import io.github.llyyyq.nodesight.center.telemetry.CpuSample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class DeviceServerTest {
    private static final String BODY = """
            {"platform":"linux","capabilities":["cpu"]}
            """;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static TestCertificate certificate;
    private final FakeAccess access = new FakeAccess();
    private DeviceServer server;
    private HttpClient client;
    private String address;

    @BeforeAll
    static void generate(@TempDir Path directory) throws Exception {
        certificate = TestCertificate.create(directory);
    }

    @BeforeEach
    void start() {
        server = DeviceServer.start(access, certificate.keyStore(), certificate.password(), 0);
        client = certificate.client();
        address = "127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.close();
        client.shutdownNow();
    }

    @Test
    void d01BindsOnceOverHttps() throws Exception {
        var response = bind(BODY);
        assertEquals(201, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals(JSON.readTree("""
                {"deviceId":"device","credential":"test-token"}
                """), JSON.readTree(response.body()));
        assertEquals("linux", access.platform);
        assertEquals(List.of("cpu"), access.capabilities);
        assertEquals(401, bind(BODY).statusCode());
    }

    private HttpResponse<String> bind(String body) throws Exception {
        return post(body, "application/json", request -> request.header("Authorization", "Bearer test-code"));
    }

    private HttpResponse<String> post(String body, String type, Consumer<HttpRequest.Builder> headers)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("https://" + address + "/api/v1/devices/bind"))
                .timeout(Duration.ofSeconds(5)).header("Content-Type", type)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        headers.accept(request);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void d01InvalidPayloadNeverConsumesCode() throws Exception {
        for (String body : List.of("", " ", "null", "{}", BODY + "{}", BODY.replace("linux", "mac"),
                BODY.replace("linux", "linux\",\"platform\":\"windows"),
                BODY.replace("cpu", "0cpu"), BODY.replace("cpu", "CPU"), BODY.replace("cpu", "a中"),
                BODY.replace("cpu", "a".repeat(33)), BODY.replace("cpu", "cpu\",\"cpu"),
                BODY.replace("\"cpu\"", "1"), BODY.replace("[\"cpu\"]", "null"),
                BODY.replace("}", ",\"extra\":true}"),
                BODY.replace("cpu", String.join("\",\"", IntStream.range(0, 17)
                        .mapToObj(i -> "a" + i).toList())))) {
            assertEquals(400, bind(body).statusCode(), body);
        }
        assertEquals(413, bind(" ".repeat(8192) + BODY).statusCode());
        assertEquals(415, post(BODY, "text/plain", b -> b.header("Authorization", "Bearer test-code")).statusCode());
        assertEquals(401, post(BODY, "application/json", b -> b.header("Authorization", "Bearer test-code")
                .header("Authorization", "Bearer test-code")).statusCode());
        assertNull(access.platform);
        assertEquals(201, bind("{\"platform\":\"windows\",\"capabilities\":[]}").statusCode());
    }

    @Test
    void d01RejectsPlainHttpAndWrongHostname() {
        for (String base : List.of("http://" + address, "https://localhost:" + server.port())) {
            var request = HttpRequest.newBuilder(URI.create(base + "/api/v1/devices/bind"))
                    .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.ofString(BODY)).build();
            assertThrows(IOException.class, () -> client.send(request, HttpResponse.BodyHandlers.discarding()));
        }
    }

    @Test
    void d01ThrottlesRepeatedInvalidCodes() throws Exception {
        for (int i = 0; i < 31; i++) {
            var response = post(BODY, "application/json", b -> b.header("Authorization", "Bearer invalid-code"));
            assertFalse(response.body().contains("invalid-code"));
            if (response.statusCode() == 429) {
                return;
            }
            assertEquals(401, response.statusCode());
        }
        fail("Binding was not rate limited");
    }

    @Test
    void d04RejectsAmbiguousOrUntrustedUpgradeBeforeAuthentication() {
        reject("?token=invalid", b -> {});
        reject("", b -> b.header("Origin", "https://example.org"));
        reject("", b -> b.header("Authorization", "Bearer test-token"));
        reject("", b -> b.header("X-Device-Id", "device"));
        assertEquals(0, access.checks);
        var error = assertThrows(ExecutionException.class, () -> client.newWebSocketBuilder()
                .header("Authorization", "Bearer bad-token").header("X-Device-Id", "device")
                .buildAsync(endpoint(""), new WebSocketPeer()).get(5, TimeUnit.SECONDS));
        assertEquals(401, assertInstanceOf(WebSocketHandshakeException.class, error.getCause())
                .getResponse().statusCode());
        assertEquals(1, access.checks);
        assertNull(access.current);
    }

    @Test
    void d04DeniesCredentialRevokedDuringHandshake() throws Exception {
        access.denyConnect = true;
        var peer = open();
        peer.expectClosed(1008);
        assertEquals(1, access.checks);
        assertNull(access.current);
    }

    @Test
    void d04ConnectedPrecedesCoalescedStateEvenWhenCallbacksArriveOutOfOrder() throws Exception {
        var paused = new DeviceAccess.Permission(DeviceAccess.State.PAUSED, 2);
        var resumed = new DeviceAccess.Permission(DeviceAccess.State.ACTIVE, 3);
        access.duringConnect = List.of(paused, resumed, paused);
        var peer = connected();
        var push = peer.read();
        assertEquals("deviceState", push.path("type").asText());
        assertEquals(access.current.sessionId().toString(), push.path("sessionId").asText());
        assertEquals("ACTIVE", push.path("state").asText());
        assertEquals(3, push.path("epoch").asLong());
        assertTrue(access.beats.isEmpty());
        peer.send(heartbeat(access.current));
        assertEquals("heartbeatAck", peer.read().path("type").asText());
    }

    @Test
    void d03ReplacementHasItsOwnCloseCallbackAndHandle() throws Exception {
        var first = connected();
        var original = access.current;
        Runnable closeFirst = access.close;
        var second = connected();
        closeFirst.run();
        first.expectClosed(1008);
        assertSame(original, access.disconnected.poll(5, TimeUnit.SECONDS));
        second.send(heartbeat(access.current));
        assertEquals("ACTIVE", second.read().path("state").asText());
        assertSame(access.current, access.beats.poll());
    }

    @Test
    void d03StaleHeartbeatClosesOnlyOriginalSocket() throws Exception {
        var first = connected();
        var original = access.current;
        var second = connected();
        first.send(heartbeat(original));
        first.expectClosed(1008);
        assertSame(original, access.beats.poll());
        second.send(heartbeat(access.current));
        assertEquals("heartbeatAck", second.read().path("type").asText());
    }

    @Test
    void d04PausedDeviceRetainsHeartbeatUntilRevocation() throws Exception {
        var peer = connected();
        access.state = DeviceAccess.State.PAUSED;
        peer.send(heartbeat(access.current));
        assertEquals(JSON.readTree("{\"type\":\"heartbeatAck\",\"state\":\"PAUSED\",\"epoch\":1}"), peer.read());
        access.state = DeviceAccess.State.REVOKED;
        peer.send(heartbeat(access.current));
        peer.expectClosed(1008);
    }

    @Test
    void d03InternalFailureDisconnectsOnceAndAllowsReconnect() throws Exception {
        var peer = connected();
        var original = access.current;
        access.onHeartbeat = () -> { throw new IllegalArgumentException("internal"); };
        peer.send(heartbeat(original));
        peer.expectClosed(1011);
        assertSame(original, access.disconnected.poll(5, TimeUnit.SECONDS));
        access.close.run();
        access.onHeartbeat = () -> {};
        var replacement = connected();
        replacement.send(heartbeat(access.current));
        assertEquals("heartbeatAck", replacement.read().path("type").asText());
        assertTrue(access.disconnected.isEmpty());
    }

    @Test
    void d03MetricFailuresAreTemporaryForBothDispatchAndCompletion() throws Exception {
        for (boolean async : List.of(false, true)) {
            var peer = connected();
            var session = access.current;
            peer.send(heartbeat(session));
            assertEquals(1, peer.read().path("epoch").asLong());
            var completion = new CompletableFuture<DeviceAccess.MetricReply>();
            access.metricReply = async ? completion : null;
            peer.send("""
                    {"type":"metric.sample","version":2,"epoch":1,"deviceId":"device","sessionId":"%s","sequence":1,
                     "sampledAt":"2026-01-01T00:00:00Z","metrics":{"cpuPercent":0}}
                    """.formatted(session.sessionId()));
            assertSame(session, access.metrics.poll(5, TimeUnit.SECONDS));
            if (async) {
                completion.completeExceptionally(new IllegalStateException());
            }
            peer.expectClosed(1011);
            assertSame(session, access.disconnected.poll(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void d03PolicyCloseWinsOverSubsequentWorkerFailure() throws Exception {
        var peer = connected();
        var original = access.current;
        access.onHeartbeat = () -> {
            access.close.run();
            throw new IllegalStateException();
        };
        peer.send(heartbeat(original));
        peer.expectClosed(1008);
        assertSame(original, access.disconnected.poll(5, TimeUnit.SECONDS));
        assertTrue(access.disconnected.isEmpty());
    }

    @Test
    void d03RejectsInvalidMessagesBeforeHeartbeat() throws Exception {
        for (String value : List.of("other", "session", "extra", "duplicate", "type", "binary", "oversized")) {
            var peer = connected();
            String valid = heartbeat(access.current);
            switch (value) {
                case "binary" -> peer.socket.sendBinary(ByteBuffer.wrap(new byte[]{1}), true).join();
                case "oversized" -> peer.send(" ".repeat(8192) + valid);
                case "other" -> peer.send(valid.replace("\"device\"", "\"other\""));
                case "session" -> peer.send(valid.replace(access.current.sessionId().toString(), "wrong"));
                case "extra" -> peer.send(valid.replace("}", ",\"extra\":1}"));
                case "duplicate" -> peer.send(valid.replace("}", ",\"type\":\"heartbeat\"}"));
                case "type" -> peer.send(valid.replace("heartbeat", "metrics"));
            }
            if ("oversized".equals(value)) {
                peer.expectClosed();
            } else {
                peer.expectClosed("binary".equals(value) ? 1003 : 1008);
            }
            assertTrue(access.beats.isEmpty());
        }
    }

    private String heartbeat(Session session) {
        return """
                {"type":"heartbeat","deviceId":"device","sessionId":"%s"}
                """.formatted(session.sessionId());
    }

    private URI endpoint(String query) {
        return URI.create("wss://" + address + "/api/v1/devices/session" + query);
    }

    private WebSocket.Builder authenticated() {
        return client.newWebSocketBuilder().header("Authorization", "Bearer test-token")
                .header("X-Device-Id", "device");
    }

    private void reject(String query, Consumer<WebSocket.Builder> change) {
        var builder = authenticated();
        change.accept(builder);
        var error = assertThrows(ExecutionException.class,
                () -> builder.buildAsync(endpoint(query), new WebSocketPeer()).get(5, TimeUnit.SECONDS));
        int status = assertInstanceOf(WebSocketHandshakeException.class, error.getCause()).getResponse().statusCode();
        assertTrue(status >= 400 && status < 500);
    }

    private WebSocketPeer open() throws Exception {
        var peer = new WebSocketPeer();
        peer.socket = authenticated().buildAsync(endpoint(""), peer).get(5, TimeUnit.SECONDS);
        return peer;
    }

    private WebSocketPeer connected() throws Exception {
        var peer = open();
        var message = peer.read();
        assertEquals("connected", message.path("type").asText());
        assertEquals("device", message.path("deviceId").asText());
        assertEquals(access.current.sessionId().toString(), message.path("sessionId").asText());
        return peer;
    }

    @Test
    void d01AcceptsMaximumCapabilityCountAndLength() throws Exception {
        var names = IntStream.range(0, 16)
                .mapToObj(i -> "x._-" + "a".repeat(26) + "%02d".formatted(i)).toList();
        String body = JSON.writeValueAsString(Map.of("platform", "windows", "capabilities", names));
        assertEquals(201, post(body, "application/json; charset=UTF-8",
                b -> b.header("authorization", "Bearer test-code")).statusCode());
        assertEquals(names, access.capabilities);
    }

    @Test
    void d04UpgradeLimitDoesNotBlockBinding() throws Exception {
        for (int i = 0; i < 31; i++) {
            var error = assertThrows(ExecutionException.class, () -> client.newWebSocketBuilder()
                    .header("Authorization", "Bearer bad-token").header("X-Device-Id", "device")
                    .buildAsync(endpoint(""), new WebSocketPeer()).get(5, TimeUnit.SECONDS));
            int status = assertInstanceOf(WebSocketHandshakeException.class, error.getCause())
                    .getResponse().statusCode();
            assertEquals(i < 30 ? 401 : 429, status);
        }
        assertEquals(30, access.checks);
        assertEquals(201, bind(BODY).statusCode());
    }

    @Test
    void d03FragmentedOversizedMessageCannotReachAccess() throws Exception {
        var peer = connected();
        peer.socket.sendText(" ".repeat(3000), false).get(5, TimeUnit.SECONDS);
        peer.send(" ".repeat(2000) + heartbeat(access.current));
        peer.expectClosed();
        assertTrue(access.beats.isEmpty());
        assertSame(access.current, access.disconnected.poll(5, TimeUnit.SECONDS));
    }

    @Test
    void d04AccessFailureDoesNotEchoCredentials() throws Exception {
        access.fail = true;
        var response = bind(BODY);
        assertEquals(500, response.statusCode());
        assertFalse(response.body().contains("test-code"));
        var error = assertThrows(ExecutionException.class, () -> authenticated()
                .buildAsync(endpoint(""), new WebSocketPeer()).get(5, TimeUnit.SECONDS));
        assertEquals(500, assertInstanceOf(WebSocketHandshakeException.class, error.getCause())
                .getResponse().statusCode());
    }

    @Test
    void d03CloseDuringConnectCleansOnlyTheLateHandle() throws Exception {
        var entered = new CompletableFuture<Session>();
        var release = new CompletableFuture<Void>();
        access.beforeReturn = session -> {
            entered.complete(session);
            release.orTimeout(10, TimeUnit.SECONDS).join();
        };
        var original = open();
        var late = entered.get(5, TimeUnit.SECONDS);
        try {
            var closeOriginal = access.close;
            access.beforeReturn = session -> {};
            var replacement = connected();
            closeOriginal.run();
            original.expectClosed();
            release.complete(null);
            assertSame(late, access.disconnected.poll(5, TimeUnit.SECONDS));
            replacement.send(heartbeat(access.current));
            assertEquals("ACTIVE", replacement.read().path("state").asText());
            assertSame(access.current, access.beats.poll());
            assertTrue(access.disconnected.isEmpty());
        } finally {
            release.complete(null);
        }
    }

    @Test
    void d01FullAndExpiredBindingQueueDoesNotConsumeCode() throws Exception {
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        access.beforeBind = () -> {
            entered.complete(null);
            release.orTimeout(10, TimeUnit.SECONDS).join();
        };
        var first = submitBinding("invalid");
        try {
            entered.get(5, TimeUnit.SECONDS);
            assertEquals(0, server.pendingControl());
            var queued = IntStream.range(0, 9).mapToObj(i -> submitBinding("test-code")).toList();
            var rejected = CompletableFuture.anyOf(queued.toArray(CompletableFuture[]::new));
            assertEquals(503, rejected.get(3, TimeUnit.SECONDS));
            assertEquals(8, server.pendingControl());
            assertEquals(1, queued.stream().filter(CompletableFuture::isDone).count());
            Thread.sleep(Duration.ofMillis(2100));
            release.complete(null);
            assertEquals(401, first.get(3, TimeUnit.SECONDS));
            for (var response : queued) {
                assertEquals(503, response.get(3, TimeUnit.SECONDS));
            }
            assertNull(access.platform);
            assertEquals(201, bind(BODY).statusCode());
        } finally {
            release.complete(null);
        }
    }

    private CompletableFuture<Integer> submitBinding(String code) {
        var request = HttpRequest.newBuilder(URI.create("https://" + address + "/api/v1/devices/bind"))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + code)
                .POST(HttpRequest.BodyPublishers.ofString(BODY)).build();
        return client.sendAsync(request, HttpResponse.BodyHandlers.discarding()).thenApply(HttpResponse::statusCode);
    }

    @Test
    void d03TakeoverDropsQueuedHeartbeatAndCleansRunningHandleOnce() throws Exception {
        var release = new CompletableFuture<Void>();
        access.onHeartbeat = () -> release.orTimeout(10, TimeUnit.SECONDS).join();
        var first = connected();
        var original = access.current;
        var closeFirst = access.close;
        try {
            first.send(heartbeat(original));
            assertSame(original, access.beats.poll(5, TimeUnit.SECONDS));
            first.send(heartbeat(original));
            first.expectPongBeforeAck();
            var replacement = connected();
            closeFirst.run();
            first.expectClosed();
            release.complete(null);
            assertSame(original, access.disconnected.poll(5, TimeUnit.SECONDS));
            replacement.send(heartbeat(access.current));
            assertEquals("ACTIVE", replacement.read().path("state").asText());
            assertSame(access.current, access.beats.poll());
            assertTrue(access.disconnected.isEmpty());
            assertTrue(access.beats.isEmpty());
        } finally {
            release.complete(null);
        }
    }

    @Test
    void d03ServerCloseReclaimsBindingAndHeartbeatWorkers() throws Exception {
        var workers = new LinkedBlockingQueue<Thread>();
        access.beforeBind = () -> workers.add(Thread.currentThread());
        access.onHeartbeat = access.beforeBind;
        assertEquals(201, bind(BODY).statusCode());
        var peer = connected();
        for (int i = 0; i < 2; i++) {
            peer.send(heartbeat(access.current));
            assertEquals("ACTIVE", peer.read().path("state").asText());
        }
        server.close();
        assertEquals(3, workers.stream().distinct().count());
        for (var worker : workers) {
            worker.join(Duration.ofSeconds(1));
            assertFalse(worker.isAlive());
        }
    }

    @Test
    void d02QueuedHeartbeatKeepsBothIngressTimes() throws Exception {
        var release = new CompletableFuture<Void>();
        access.onHeartbeat = () -> release.orTimeout(5, TimeUnit.SECONDS).join();
        var peer = connected();
        try {
            peer.send(heartbeat(access.current));
            assertSame(access.current, access.beats.poll(5, TimeUnit.SECONDS));
            Instant before = Instant.now();
            long start = System.nanoTime();
            peer.send(heartbeat(access.current));
            // 同一连接先收到 Pong，证明第二条心跳已入队，第一条仍在处理中。
            peer.expectPongBeforeAck();
            long end = System.nanoTime();
            Instant after = Instant.now();
            Thread.sleep(Duration.ofSeconds(1));
            release.complete(null);
            assertEquals("ACTIVE", peer.read().path("state").asText());
            assertEquals("ACTIVE", peer.read().path("state").asText());
            assertSame(access.current, access.beats.poll());
            assertAll(
                    () -> assertFalse(access.receivedAt.isBefore(before) || access.receivedAt.isAfter(after)),
                    () -> assertTrue(access.receivedNanos - start >= 0 && end - access.receivedNanos >= 0));
        } finally {
            release.complete(null);
        }
    }

    private static final class FakeAccess implements DeviceAccess {
        volatile Runnable beforeBind = () -> {};
        volatile Runnable onHeartbeat = () -> {};
        volatile Instant receivedAt;
        volatile long receivedNanos;
        volatile String platform;
        volatile List<String> capabilities;
        volatile State state = State.ACTIVE;
        volatile Session current;
        final BlockingQueue<Session> metrics = new LinkedBlockingQueue<>();
        volatile CompletableFuture<MetricReply> metricReply;

        @Override
        public CompletableFuture<MetricReply> metric(Session session, CpuSample sample, long nanos) {
            metrics.add(session);
            if (metricReply == null) {
                throw new IllegalArgumentException();
            }
            return metricReply;
        }

        @Override
        public List<String> metricCapabilities(Session session) {
            return List.of("cpu");
        }

        volatile List<Permission> duringConnect = List.of();
        volatile Runnable close;
        volatile boolean fail;
        volatile boolean denyConnect;
        volatile Consumer<Session> beforeReturn = session -> {};
        volatile int checks;
        final BlockingQueue<Session> disconnected = new LinkedBlockingQueue<>();
        final BlockingQueue<Session> beats = new LinkedBlockingQueue<>();

        @Override
        public synchronized Optional<Registration> bind(String code, String platform, List<String> capabilities) {
            beforeBind.run();
            if (fail) {
                throw new IllegalStateException(code);
            }
            if (!"test-code".equals(code) || this.platform != null) {
                return Optional.empty();
            }
            this.platform = platform;
            this.capabilities = capabilities;
            return Optional.of(new Registration("device", "test-token"));
        }

        @Override
        public boolean accepts(String id, String token) {
            if (fail) {
                throw new IllegalStateException(token);
            }
            checks++;
            return "device".equals(id) && "test-token".equals(token);
        }

        @Override
        public Optional<Session> connect(String id, String token, Runnable closeConnection, Consumer<Permission> notify) {
            if (denyConnect || !"device".equals(id) || !"test-token".equals(token)) {
                return Optional.empty();
            }
            close = closeConnection;
            var session = new Session(id, UUID.randomUUID());
            current = session;
            for (var permission : duringConnect) {
                notify.accept(permission);
            }
            beforeReturn.accept(session);
            return Optional.of(session);
        }

        @Override
        public Optional<State> heartbeat(Session session) {
            return heartbeat(session, Instant.now(), System.nanoTime());
        }

        @Override
        public Optional<Permission> heartbeatPermission(Session session, Instant receivedAt, long receivedNanos) {
            this.receivedAt = receivedAt;
            this.receivedNanos = receivedNanos;
            beats.add(session);
            onHeartbeat.run();
            return session == current ? Optional.of(new Permission(state, 1)) : Optional.empty();
        }

        @Override
        public void disconnect(Session session) {
            disconnected.add(session);
        }
    }
}
