package io.github.llyyyq.nodesight.center.transport;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.llyyyq.nodesight.center.device.DeviceAccess;
import io.github.llyyyq.nodesight.center.device.DeviceSessions.Session;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.websocket.WsContext;
import io.javalin.websocket.WsMessageContext;
import org.eclipse.jetty.websocket.api.Callback;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;

final class DeviceRoutes {
    static final int MAX_BYTES = 4096;
    private static final System.Logger LOG = System.getLogger(DeviceRoutes.class.getName());
    private static final String SESSION_PATH = "/api/v1/devices/session";
    private static final String HANDLE = "device.session";
    private static final Pattern CAPABILITY = Pattern.compile("[a-z][a-z0-9._-]{0,31}");
    private static final Pattern BEARER = Pattern.compile("Bearer ([a-zA-Z0-9._~+/-]+=*)");
    private static final Pattern JSON_TYPE = Pattern.compile("application/json(?: *; *charset=utf-8)?",
            Pattern.CASE_INSENSITIVE);
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final DeviceAccess access;
    private final AuthLimit bindings = new AuthLimit();
    private final AuthLimit upgrades = new AuthLimit();
    private final DeviceWork work;

    DeviceRoutes(DeviceAccess access, DeviceWork work) {
        this.work = work;
        this.access = access;
    }

    void register(RoutesConfig routes) {
        routes.post("/api/v1/devices/bind", this::bind);
        routes.wsBeforeUpgrade(SESSION_PATH, this::authenticate);
        routes.ws(SESSION_PATH, ws -> {
            ws.onConnect(this::connect);
            ws.onMessage(this::heartbeat);
            ws.onBinaryMessage(ctx -> close(ctx, 1003, "Text required"));
            ws.onError(ctx -> close(ctx, 1011, "Connection failed"));
            ws.onClose(this::disconnect);
        });
    }

    private record PendingHeartbeat(Session session, Instant receivedAt, long receivedNanos) {}

    // 关闭可能早于 connect 返回。交接句柄时只锁本连接，外部回调在锁外执行。
    private final class Connection {
        private static final int MAX_PENDING = 4;
        private final ArrayDeque<PendingHeartbeat> pending = new ArrayDeque<>();
        private boolean acknowledged;
        private int overflow;
        private Runnable queued;
        private boolean processing;
        private volatile Session session;
        private boolean closed;

        synchronized boolean attach(Session handle) {
            if (closed) {
                return false;
            }
            session = handle;
            return true;
        }

        // 每条连接同时只占一个工作队列位置。
        synchronized void offer(WsContext ctx, PendingHeartbeat beat) {
            if (closed) {
                return;
            }
            if (pending.size() == MAX_PENDING) {
                overflow++;
                throw new RejectedExecutionException();
            }
            pending.addLast(beat);
            if (pending.size() == 1) {
                dispatch(ctx);
            }
        }

        private void dispatch(WsContext ctx) {
            var executor = acknowledged ? work.regularBeats : work.firstBeats;
            var beat = pending.getFirst();
            queued = () -> processHeartbeat(ctx, this, beat);
            executor.execute(queued);
        }

        synchronized boolean begin() {
            queued = null;
            processing = !closed;
            return processing;
        }

        synchronized boolean finish() {
            processing = false;
            return closed;
        }

        synchronized void sent(WsContext ctx) {
            if (!closed) {
                acknowledged = true;
                pending.removeFirst();
                if (!pending.isEmpty()) {
                    dispatch(ctx);
                }
            }
        }

        synchronized Session detach() {
            closed = true;
            if (queued != null) {
                (acknowledged ? work.regularBeats : work.firstBeats).remove(queued);
                queued = null;
            }
            if (session != null && !pending.isEmpty()) {
                LOG.log(System.Logger.Level.WARNING, "Device {0} closed with {1} unacknowledged heartbeats",
                        session.deviceId(), pending.size() + overflow);
            }
            pending.clear();
            var handle = session;
            session = null;
            // 首次心跳可能持有设备锁。由正在处理它的工作线程负责最终断开。
            return processing ? null : handle;
        }
    }

    private void disconnect(WsContext ctx) {
        Connection connection = ctx.attribute(HANDLE);
        disconnect(connection.detach());
    }

    private void disconnect(Session session) {
        if (session != null) {
            try {
                access.disconnect(session);
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "Device disconnect failed");
            }
        }
    }

    private static String unique(Context ctx, String name, int status) {
        var values = ctx.req().getHeaders(name);
        if (!values.hasMoreElements()) {
            throw new HttpResponseException(status);
        }
        String value = values.nextElement();
        if (values.hasMoreElements() || value.isBlank() || value.contains(",")) {
            throw new HttpResponseException(status);
        }
        return value;
    }

    private static String credential(Context ctx) {
        if (ctx.req().getQueryString() != null || ctx.header("Origin") != null) {
            throw new HttpResponseException(403);
        }
        var match = BEARER.matcher(unique(ctx, "Authorization", 401));
        if (!match.matches()) {
            throw new HttpResponseException(401);
        }
        return match.group(1);
    }

    private void bind(Context ctx) {
        ctx.header("Cache-Control", "no-store");
        bindings.check();
        String code = credential(ctx);
        if (!JSON_TYPE.matcher(unique(ctx, "Content-Type", 415)).matches()) {
            throw new HttpResponseException(415);
        }
        var body = readBody(ctx);
        String platform = body.path("platform").textValue();
        var capabilities = body.path("capabilities");
        if (body.size() != 2 || !("linux".equals(platform) || "windows".equals(platform))
                || !capabilities.isArray() || capabilities.size() > 16) {
            throw new HttpResponseException(400);
        }
        List<String> names = new ArrayList<>();
        for (var item : capabilities) {
            if (!item.isTextual() || !CAPABILITY.matcher(item.textValue()).matches()
                    || names.contains(item.textValue())) {
                throw new HttpResponseException(400);
            }
            names.add(item.textValue());
        }
        long submitted = System.nanoTime();
        ctx.future(() -> {
            try {
                return CompletableFuture.runAsync(() -> {
                    if (work.expired(submitted)) {
                        ctx.status(503);
                    } else {
                        registerDevice(ctx, code, platform, names);
                    }
                }, work.bindings);
            } catch (RejectedExecutionException full) {
                ctx.status(503);
                return CompletableFuture.completedFuture(null);
            }
        });
    }

    private void registerDevice(Context ctx, String code, String platform, List<String> names) {
        try {
            var registration = access.bind(code, platform, List.copyOf(names));
            if (registration.isEmpty()) {
                ctx.status(401);
                return;
            }
            ctx.status(201).contentType("application/json").result(JSON.writeValueAsString(registration.get()));
        } catch (IOException | RuntimeException failure) {
            throw new HttpResponseException(500);
        }
    }

    private static JsonNode readBody(Context ctx) {
        try {
            byte[] bytes = ctx.req().getInputStream().readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                throw new HttpResponseException(413);
            }
            return JSON.readTree(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException invalid) {
            throw new HttpResponseException(400);
        }
    }

    private void authenticate(Context ctx) {
        upgrades.check();
        String token = credential(ctx);
        String id = unique(ctx, "X-Device-Id", 401);
        boolean accepted;
        try {
            accepted = access.accepts(id, token);
        } catch (RuntimeException failure) {
            throw new HttpResponseException(500);
        }
        if (!accepted) {
            throw new HttpResponseException(401);
        }
        ctx.attribute(HANDLE, new Connection());
    }

    private void connect(WsContext ctx) {
        try {
            String token = ctx.header("Authorization").substring("Bearer ".length());
            var result = access.connect(ctx.header("X-Device-Id"), token, () -> reject(ctx));
            if (result.isEmpty()) {
                reject(ctx);
                return;
            }
            var session = result.get();
            Connection connection = ctx.attribute(HANDLE);
            if (!connection.attach(session)) {
                disconnect(session);
                return;
            }
            ctx.send(JSON.writeValueAsString(Map.of("type", "connected", "deviceId", session.deviceId(),
                    "sessionId", session.sessionId())));
        } catch (IOException | RuntimeException failure) {
            reject(ctx);
        }
    }

    private void heartbeat(WsMessageContext ctx) {
        long receivedNanos = System.nanoTime();
        Instant receivedAt = Instant.now();
        try {
            Connection connection = ctx.attribute(HANDLE);
            Session session = connection.session;
            JsonNode body = JSON.readTree(ctx.message());
            if (session == null || body.size() != 3 || !"heartbeat".equals(body.path("type").textValue())
                    || !session.deviceId().equals(body.path("deviceId").textValue())
                    || !session.sessionId().toString().equals(body.path("sessionId").textValue())) {
                reject(ctx);
                return;
            }
            connection.offer(ctx, new PendingHeartbeat(session, receivedAt, receivedNanos));
        } catch (RejectedExecutionException full) {
            busy(ctx);
        } catch (IOException | RuntimeException failure) {
            reject(ctx);
        }
    }

    private void processHeartbeat(WsContext ctx, Connection connection, PendingHeartbeat beat) {
        Session session = beat.session();
        if (work.expired(beat.receivedNanos())) {
            busy(ctx);
            return;
        }
        try {
            if (!connection.begin()) {
                return;
            }
            DeviceAccess.State state;
            try {
                state = access.heartbeat(session, beat.receivedAt(), beat.receivedNanos())
                        .orElse(DeviceAccess.State.REVOKED);
            } finally {
                if (connection.finish()) {
                    disconnect(session);
                }
            }
            if (connection.session != session) {
                return;
            }
            if (state == DeviceAccess.State.REVOKED) {
                reject(ctx);
                return;
            }
            String ack = JSON.writeValueAsString(Map.of("type", "heartbeatAck", "state", state));
            ctx.session.sendText(ack, Callback.from(() -> {
                try {
                    connection.sent(ctx);
                } catch (RejectedExecutionException full) {
                    busy(ctx);
                }
            }, failure -> reject(ctx)));
        } catch (IOException | RuntimeException failure) {
            reject(ctx);
        }
    }

    private void busy(WsContext ctx) {
        close(ctx, 1013, "Server busy");
    }

    private void reject(WsContext ctx) {
        close(ctx, 1008, "Session rejected");
    }

    private void close(WsContext ctx, int code, String reason) {
        disconnect(ctx);
        ctx.closeSession(code, reason);
    }

    // 仅监听回环地址，每个入口共用一份计数，避免按未认证身份分配内存。
    private static final class AuthLimit {
        private static final long WINDOW_NANOS = Duration.ofMinutes(1).toNanos();
        private static final int MAX_ATTEMPTS = 30;
        private long start = System.nanoTime();
        private int attempts;

        synchronized void check() {
            long now = System.nanoTime();
            if (now - start >= WINDOW_NANOS) {
                start = now;
                attempts = 0;
            }
            if (attempts >= MAX_ATTEMPTS) {
                throw new HttpResponseException(429);
            }
            attempts++;
        }
    }
}
