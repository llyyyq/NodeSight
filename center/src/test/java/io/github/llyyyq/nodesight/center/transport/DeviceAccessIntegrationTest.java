package io.github.llyyyq.nodesight.center.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.llyyyq.nodesight.center.telemetry.CpuHistory;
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
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
    void d01FailedWelcomeAbortsUnclaimedSocketWithoutHidingMismatch(@TempDir Path dir) throws Exception {
        try (var registry = DeviceRegistry.open(dir.resolve("db")); var client = certificate.client();
             var server = start(registry)) {
            var network = new Network(client, server.port());
            var device = network.bind(registry.issue("welcome").code());
            var peer = new WebSocketPeer();
            peer.socket = network.headers(device).buildAsync(network.endpoint(""), peer).get(5, TimeUnit.SECONDS);
            try {
                var mismatch = new Registration("unexpected-device", "");
                var error = assertThrows(AssertionError.class, () -> network.welcome(peer, mismatch));
                assertTrue(error.getMessage().contains("unexpected-device"));
                assertTrue(peer.socket.isOutputClosed(), "unclaimed socket still open");
            } finally {
                peer.socket.abort();
            }
        }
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
            replacement.state("PAUSED", 2);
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
            live.state("ACTIVE", 2);
            live.heartbeat("ACTIVE");
        }
    }

    @Test
    void d01BindingRunsOutsideJettyUnderWriteLock(@TempDir Path directory) throws Exception {
        var database = directory.resolve("devices.db");
        try (var registry = DeviceRegistry.open(database);
             var client = certificate.client();
             var server = start(registry);
             var lock = DriverManager.getConnection("jdbc:sqlite:" + database);
             var sql = lock.createStatement()) {
            var network = new Network(client, server.port());
            var existing = network.bind(registry.issue("existing").code());
            var original = network.connect(existing);
            original.heartbeat("ACTIVE");
            var request = network.bindRequest(registry.issue("new").code());
            sql.execute("BEGIN IMMEDIATE");
            var pending = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
            try {
                var writer = awaitStoreCall("bind");
                assertFalse(Arrays.stream(writer).anyMatch(frame ->
                        frame.getClassName().startsWith("org.eclipse.jetty.")), "SQLite bind on Jetty callback");
                original.heartbeat("ACTIVE");
                var replacement = network.connect(existing);
                original.peer().expectClosed();
                replacement.heartbeat("ACTIVE");
                assertFalse(pending.isDone());
            } finally {
                sql.execute("ROLLBACK");
            }
            assertEquals(201, pending.get(5, TimeUnit.SECONDS).statusCode());
            assertEquals(401, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void d03FirstHeartbeatDoesNotBlockFramesOrOtherDevices(@TempDir Path directory) throws Exception {
        var database = directory.resolve("devices.db");
        try (var registry = DeviceRegistry.open(database);
             var client = certificate.client();
             var server = start(registry);
             var lock = DriverManager.getConnection("jdbc:sqlite:" + database);
             var sql = lock.createStatement()) {
            var network = new Network(client, server.port());
            var active = network.connect(network.bind(registry.issue("active").code()));
            var first = network.connect(network.bind(registry.issue("first").code()));
            active.heartbeat("ACTIVE");
            sql.execute("BEGIN IMMEDIATE");
            try {
                first.sendHeartbeat();
                awaitStoreCall("saveHeartbeat");
                assertEquals(2, registry.sessionCounts().activeConnections());
                assertEquals(1, registry.sessionCounts().onlineDevices());
                first.sendHeartbeat();
                first.peer().expectPongBeforeAck();
                active.heartbeat("ACTIVE");
                try (var rows = sql.executeQuery("SELECT count(*) FROM devices WHERE last_heartbeat IS NOT NULL")) {
                    assertTrue(rows.next());
                    assertEquals(1, rows.getInt(1));
                }
            } finally {
                sql.execute("ROLLBACK");
            }
            first.expectAck("ACTIVE");
            first.expectAck("ACTIVE");
            try (var rows = sql.executeQuery("SELECT count(*) FROM devices WHERE last_heartbeat IS NOT NULL")) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
            }
        }
    }

    @Test
    void d03TakeoverDiscardsQueuedFirstHeartbeat(@TempDir Path directory) throws Exception {
        var database = directory.resolve("devices.db");
        try (var registry = DeviceRegistry.open(database);
             var client = certificate.client();
             var server = start(registry);
             var lock = DriverManager.getConnection("jdbc:sqlite:" + database);
             var sql = lock.createStatement()) {
            var network = new Network(client, server.port());
            var writer = network.connect(network.bind(registry.issue("writer").code()));
            var device = network.bind(registry.issue("target").code());
            var original = network.connect(device);
            var barrier = network.connect(network.bind(registry.issue("barrier").code()));
            Connection replacement;
            sql.execute("BEGIN IMMEDIATE");
            try {
                writer.sendHeartbeat();
                awaitStoreCall("saveHeartbeat");
                original.sendHeartbeat();
                original.peer().expectPongBeforeAck();
                replacement = network.connect(device);
                original.peer().expectClosed();
            } finally {
                sql.execute("ROLLBACK");
            }
            writer.expectAck("ACTIVE");
            // 首次心跳共用单线程队列，后发任务完成即表示旧任务已出队或取消。
            barrier.heartbeat("ACTIVE");
            var target = registry.devices().stream().filter(d -> d.deviceId().equals(device.deviceId()))
                    .findFirst().orElseThrow();
            assertNull(target.lastHeartbeatAt());
            assertEquals(HeartbeatStatus.WAITING_FOR_HEARTBEAT, target.heartbeatStatus());
            replacement.heartbeat("ACTIVE");
        }
    }

    @Test
    void d03FloodClosesOnlyTheBusyConnection(@TempDir Path directory) throws Exception {
        var database = directory.resolve("devices.db");
        try (var registry = DeviceRegistry.open(database);
             var client = certificate.client();
             var server = start(registry);
             var lock = DriverManager.getConnection("jdbc:sqlite:" + database);
             var sql = lock.createStatement()) {
            var network = new Network(client, server.port());
            var device = network.bind(registry.issue("busy").code());
            var busy = network.connect(device);
            sql.execute("BEGIN IMMEDIATE");
            try {
                busy.sendHeartbeat();
                awaitStoreCall("saveHeartbeat");
                for (int i = 0; i < 4; i++) {
                    busy.sendHeartbeat();
                }
                busy.peer().expectBusy();
            } finally {
                sql.execute("ROLLBACK");
            }
            network.connect(device).heartbeat("ACTIVE");
        }
    }

    @Test
    void d03FailedFirstWriteCannotAcknowledgeOrAdvanceHeartbeat(@TempDir Path directory) throws Exception {
        var database = directory.resolve("devices.db");
        try (var registry = DeviceRegistry.open(database);
             var client = certificate.client();
             var server = start(registry);
             var db = DriverManager.getConnection("jdbc:sqlite:" + database);
             var sql = db.createStatement()) {
            var network = new Network(client, server.port());
            var device = network.bind(registry.issue("first").code());
            var connection = network.connect(device);
            sql.execute("""
                    CREATE TRIGGER reject_heartbeat BEFORE UPDATE OF last_heartbeat ON devices
                    BEGIN SELECT RAISE(ABORT, 'write failed'); END
                    """);
            try {
                connection.sendHeartbeat();
                connection.peer().expectClosed(1011);
                assertEquals(HeartbeatStatus.WAITING_FOR_HEARTBEAT, registry.devices().getFirst().heartbeatStatus());
            } finally {
                sql.execute("DROP TRIGGER reject_heartbeat");
            }
            network.connect(device).heartbeat("ACTIVE");
        }
    }

    private static StackTraceElement[] awaitStoreCall(String method) throws InterruptedException {
        long start = System.nanoTime();
        do {
            for (var stack : Thread.getAllStackTraces().values()) {
                if (Arrays.stream(stack).anyMatch(frame -> frame.getClassName().endsWith(".DeviceStore")
                        && frame.getMethodName().equals(method))) {
                    return stack;
                }
            }
            Thread.sleep(5);
        } while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3));
        throw new AssertionError("Did not observe SQLite write: " + method);
    }

    @Test
    void cpuShortPauseInvalidatesBaselineAndRejectsDelayedPoint(@TempDir Path dir) throws Exception {
        try (var registry = DeviceRegistry.open(dir.resolve("devices.db")); var client = certificate.client();
             var server = start(registry)) {
            var network = new Network(client, server.port());
            var device = network.bind(registry.issue("cpu").code());
            var c = network.connect(device);
            c.heartbeat("ACTIVE");
            var point = metric(c);
            c.peer.send(point.toString());
            assertEquals("ACCEPTED", c.peer.read().path("status").asText());
            assertEquals("FRESH", registry.cpu(c.deviceId).status());
            var at = registry.devices().getFirst().lastHeartbeatAt();
            assertTrue(registry.pause(c.deviceId));
            assertTrue(registry.resume(c.deviceId));
            assertEquals("STALE", registry.cpu(c.deviceId).status());
            assertEquals(at, registry.devices().getFirst().lastHeartbeatAt());
            c.peer.send(point.put("sequence", 99).toString());
            var reply = c.peer.read();
            while ("deviceState".equals(reply.path("type").asText())) {
                reply = c.peer.read();
            }
            assertEquals("PERMIT_EXPIRED", reply.path("status").asText());
            assertEquals("ACTIVE", reply.path("state").asText());
            assertEquals(3, reply.path("epoch").asLong());
            assertEquals(1, registry.history(c.deviceId, 15).size());
            c.peer.send(point.put("sequence", 2).put("epoch", 3).toString());
            assertEquals("ACCEPTED", c.peer.read().path("status").asText());
            assertEquals("FRESH", registry.cpu(c.deviceId).status());
        }
    }

    @Test
    void cpuContractUsesRealSessionAndCommitsBeforeAck(@TempDir Path dir) throws Exception {
        var db = dir.resolve("devices.db");
        try (var registry = DeviceRegistry.open(db); var client = certificate.client(); var server = start(registry)) {
            var network = new Network(client, server.port());
            var device = network.bind(registry.issue("cpu").code());
            var c = network.connect(device);
            assertEquals(1, c.heartbeat("ACTIVE"));
            var before = registry.devices().getFirst().lastHeartbeatAt();
            var point = metric(c);
            c.peer.send(point.toString());
            var ack = c.peer.read();
            assertEquals("metricAck", ack.path("type").asText());
            assertEquals("ACCEPTED", ack.path("status").asText());
            assertEquals(c.sessionId.toString(), ack.path("sessionId").asText());
            assertEquals(point.path("sequence"), ack.path("sequence"));
            var committed = registry.metricHealth().committedAt();
            assertNotNull(committed);
            try (var observer = new CpuHistory(
                    db, java.time.Clock.systemUTC(), p -> false)) {
                assertEquals(42.5, observer.latest(c.deviceId, c.sessionId.toString()).orElseThrow().cpuPercent());
            }
            c.peer.send(point.toString());
            assertEquals("DUPLICATE", c.peer.read().path("status").asText());
            point.withObject("/metrics").put("cpuPercent", 0);
            c.peer.send(point.toString());
            assertEquals("CONFLICT", c.peer.read().path("status").asText());
            assertEquals(committed, registry.metricHealth().committedAt());
            assertEquals(3, registry.metricHealth().count());
            point.put("sequence", 2);
            c.peer.send(point.toString());
            assertEquals("ACCEPTED", c.peer.read().path("status").asText());
            point.put("sequence", 3);
            point.withObject("/metrics").remove("cpuPercent");
            point.putObject("missingReasons").put("cpuPercent", "NO_INTERVAL");
            c.peer.send(point.toString());
            assertEquals("ACCEPTED", c.peer.read().path("status").asText());
            assertEquals(before, registry.devices().getFirst().lastHeartbeatAt());
            assertTrue(registry.pause(c.deviceId));
            c.state("PAUSED", 2);
            c.peer.send(point.toString());
            var paused = c.peer.read();
            assertEquals("PAUSED", paused.path("status").asText());
            assertEquals("PAUSED", paused.path("state").asText());
            assertEquals(2, paused.path("epoch").asLong());
            assertEquals(2, c.heartbeat("PAUSED"));
            assertTrue(registry.resume(c.deviceId));
            c.state("ACTIVE", 3);
            assertEquals(3, c.heartbeat("ACTIVE"));
            point.put("epoch", 3);
            try (var conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                 var sql = conn.createStatement()) {
                sql.execute("CREATE TRIGGER fail_point BEFORE INSERT ON cpu_point BEGIN SELECT RAISE(ABORT,'fail'); END");
                c.peer.send(point.put("sequence", 4).toString());
                assertEquals("STORAGE_ERROR", c.peer.read().path("status").asText());
                sql.execute("DROP TRIGGER fail_point");
            }
            c.peer.send(point.toString());
            assertEquals("ACCEPTED", c.peer.read().path("status").asText());
        }
    }

    static ObjectNode metric(Connection c) throws Exception {
        return metric(c, "metric-v2.json");
    }

    static ObjectNode metric(Connection c, String example) throws Exception {
        var path = Path.of("../contracts/examples", example);
        var point = (ObjectNode) JSON.readTree(Files.readString(path));
        return point.put("deviceId", c.deviceId).put("sessionId", c.sessionId.toString());
    }

    @Test
    void cpuInvalidFramesCloseOnlyTheirOwnConnection(@TempDir Path dir) throws Exception {
        try (var registry = DeviceRegistry.open(dir.resolve("devices.db")); var client = certificate.client();
             var server = start(registry)) {
            var network = new Network(client, server.port());
            var device = network.bind(registry.issue("cpu").code());
            var early = network.connect(device);
            early.peer.send(metric(early).toString());
            early.peer.expectClosed(1008);
            for (int i = 0; i < 15; i++) {
                var c = network.connect(device);
                c.heartbeat("ACTIVE");
                var point = i == 0 ? metric(c, "metric-v1.json") : metric(c);
                switch (i) {
                    case 14 -> point.put("version", 1);
                    case 8 -> point.remove("epoch");
                    case 9 -> point.put("epoch", 0);
                    case 10 -> point.put("epoch", 1.5);
                    case 11 -> point.put("epoch", 2);
                    case 12 -> point.put("epoch", "1");
                    case 13 -> point.put("epoch", java.math.BigInteger.ONE.shiftLeft(63));
                    case 1 -> point.withObject("/metrics").putNull("cpuPercent");
                    case 2 -> point.withObject("/metrics").put("cpuPercent", 101);
                    case 3 -> point.put("sessionId", "wrong");
                    case 4 -> point.put("sequence", 1.5);
                    case 5 -> point.putObject("missingReasons").put("cpuPercent", "NO_INTERVAL");
                    case 6 -> point.put("sampledAt", "bad");
                    case 7 -> point.withObject("/metrics").put("cpuPercent", "0");
                }
                c.peer.send(point.toString());
                c.peer.expectClosed(1008);
            }
        }
    }

    @Test
    void cpuBusyDoesNotBlockHeartbeatOrLeakIntoReplacement(@TempDir Path dir) throws Exception {
        var db = dir.resolve("devices.db");
        try (var registry = DeviceRegistry.open(db); var client = certificate.client(); var server = start(registry);
             var conn = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = conn.createStatement()) {
            var network = new Network(client, server.port());
            var device = network.bind(registry.issue("cpu").code());
            var c = network.connect(device);
            c.heartbeat("ACTIVE");
            var point = metric(c);
            sql.execute("BEGIN IMMEDIATE");
            try {
                for (int i = 1; i <= 9; i++) {
                    c.peer.send(point.put("sequence", i).toString());
                }
                var busy = c.peer.read();
                assertEquals(9, busy.path("sequence").longValue());
                assertEquals("BUSY", busy.path("status").asText());
                assertEquals(1, registry.cpu(c.deviceId).dropped());
                var stats = registry.metricHealth();
                assertEquals(8, stats.pending());
                assertEquals(8, stats.maxPending());
                assertTrue(stats.backlog());
                assertTrue(stats.recentDrop());
                assertEquals(1, stats.dropped());
                assertEquals(0, stats.count());
                assertNull(stats.committedAt());
                c.heartbeat("ACTIVE");
                var next = network.connect(device);
                next.heartbeat("ACTIVE");
                c.peer.expectClosed(1008);
                sql.execute("ROLLBACK");
                next.peer.send(metric(next).toString());
                assertEquals("ACCEPTED", next.peer.read().path("status").asText());
                var history = registry.history(next.deviceId, 15);
                assertEquals(1, history.size());
                assertEquals(next.sessionId.toString(), history.getFirst().sessionId());
            } finally {
                conn.close();
            }
        }
    }

    private static DeviceServer start(DeviceRegistry registry) {
        return DeviceServer.start(registry, certificate.keyStore(), certificate.password(), 0);
    }

    record Network(HttpClient client, int port) {
        HttpRequest bindRequest(String code) {
            return bindRequest(code, List.of("cpu"));
        }

        HttpRequest bindRequest(String code, List<String> capabilities) {
            return HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + port + "/api/v1/devices/bind"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer " + code)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""
                            {"platform":"linux","capabilities":%s}
                            """.formatted(JSON.valueToTree(capabilities).toString()))).build();
        }

        Registration bind(String code) throws Exception {
            return bind(code, List.of("cpu"));
        }

        Registration bind(String code, List<String> capabilities) throws Exception {
            var response = client.send(bindRequest(code, capabilities), HttpResponse.BodyHandlers.ofString());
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
            return welcome(peer, device);
        }

        Connection welcome(WebSocketPeer peer, Registration device) throws Exception {
            try {
                var message = peer.read();
                assertEquals("connected", message.path("type").asText());
                assertEquals(device.deviceId(), message.path("deviceId").asText());
                return new Connection(peer, device.deviceId(), UUID.fromString(message.path("sessionId").asText()),
                        message.path("metricCapabilities"));
            } catch (Exception | Error failure) {
                try {
                    peer.socket.abort();
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }
    }

    record Connection(WebSocketPeer peer, String deviceId, UUID sessionId,
                      JsonNode metricCapabilities) implements AutoCloseable {
        @Override
        public void close() {
            peer.socket.abort();
        }

        void state(String expected, long epoch) throws Exception {
            var push = peer.read();
            assertEquals("deviceState", push.path("type").asText());
            assertEquals(sessionId.toString(), push.path("sessionId").asText());
            assertEquals(expected, push.path("state").asText());
            assertEquals(epoch, push.path("epoch").asLong());
        }

        long heartbeat(String expected) throws Exception {
            sendHeartbeat();
            return expectAck(expected);
        }

        void sendHeartbeat() throws Exception {
            peer.send(JSON.writeValueAsString(Map.of("type", "heartbeat", "deviceId", deviceId,
                    "sessionId", sessionId)));
        }

        long expectAck(String expected) throws Exception {
            var response = peer.read();
            assertEquals("heartbeatAck", response.path("type").asText());
            assertEquals(expected, response.path("state").asText());
            return response.path("epoch").asLong();
        }
    }
}
