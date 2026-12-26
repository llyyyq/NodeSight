package io.github.llyyyq.nodesight.center.transport;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.util.JsonParserDelegate;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import io.github.llyyyq.nodesight.center.device.DeviceAccess;
import io.github.llyyyq.nodesight.center.telemetry.CpuSample;
import io.github.llyyyq.nodesight.center.telemetry.Memory;
import io.github.llyyyq.nodesight.center.telemetry.HostMetrics;
import io.github.llyyyq.nodesight.center.device.DeviceSessions.Session;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.websocket.WsContext;
import io.javalin.websocket.WsMessageContext;
import org.eclipse.jetty.websocket.api.Callback;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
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
    private static final ObjectReader FRAMES = JSON.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final BigDecimal MAX_CPU = BigDecimal.valueOf(100);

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
            ws.onMessage(this::message);
            ws.onBinaryMessage(ctx -> close(ctx, 1003, "Text required"));
            ws.onError(this::internalError);
            ws.onClose(this::disconnect);
        });
    }

    private record PendingHeartbeat(Session session, Instant receivedAt, long receivedNanos) {}

    // 关闭可能早于 connect 返回。交接句柄时只锁本连接，外部回调在锁外执行。
    private final class Connection {
        private static final int MAX_PENDING = 4;
        private final ArrayDeque<PendingHeartbeat> pending = new ArrayDeque<>();
        private volatile boolean acknowledged;
        private boolean welcomed;
        private long latestEpoch = 1;
        private DeviceAccess.Permission pendingState;
        private int overflow;
        private Runnable queued;
        private boolean processing;
        private volatile Session session;
        private boolean closed;
        private final ArrayDeque<Outbound> control = new ArrayDeque<>();
        private final ArrayDeque<Outbound> metrics = new ArrayDeque<>();
        private boolean sending;
        // 限制不读取回执的对端造成的输出积压，独立于每设备 8 点的入库容量。
        private final Semaphore replies = new Semaphore(64);

        private record Outbound(String text, Runnable sent) {}

        void send(WsContext ctx, String text, boolean priority, Runnable sent) {
            synchronized (this) {
                if (closed) {
                    return;
                }
                (priority ? control : metrics).addLast(new Outbound(text, sent));
                if (sending) {
                    return;
                }
                sending = true;
            }
            sendNext(ctx);
        }

        void notifyState(WsContext ctx, DeviceAccess.Permission permission) {
            synchronized (this) {
                if (closed || permission.epoch() <= latestEpoch) {
                    return;
                }
                latestEpoch = permission.epoch();
                pendingState = permission;
                if (!welcomed || sending) {
                    return;
                }
                sending = true;
            }
            sendNext(ctx);
        }

        synchronized void welcomeSent() {
            welcomed = true;
        }

        private void sendNext(WsContext ctx) {
            try {
                dispatchNext(ctx);
            } catch (IOException | RuntimeException failure) {
                internalError(ctx);
            }
        }

        private void dispatchNext(WsContext ctx) throws IOException {
            Outbound next;
            synchronized (this) {
                if (!closed && welcomed && pendingState != null && control.isEmpty()) {
                    var state = pendingState;
                    pendingState = null;
                    next = new Outbound(JSON.writeValueAsString(Map.of("type", "deviceState",
                            "sessionId", session.sessionId(), "state", state.state(), "epoch", state.epoch())), () -> {});
                } else {
                    next = control.isEmpty() ? metrics.pollFirst() : control.removeFirst();
                }
                if (closed || next == null) {
                    sending = false;
                    return;
                }
            }
            ctx.session.sendText(next.text(), Callback.from(() -> {
                try {
                    next.sent().run();
                    sendNext(ctx);
                } catch (RuntimeException failure) {
                    internalError(ctx);
                }
            }, failure -> internalError(ctx)));
        }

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

        private Session detach() {
            closed = true;
            control.clear();
            metrics.clear();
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

    // 关闭回调、发送失败和工作线程可能同时结束连接。仅首个调用者清理并决定关闭码。
    private boolean disconnect(WsContext ctx) {
        Connection connection = ctx.attribute(HANDLE);
        Session original;
        Session detached;
        synchronized (connection) {
            if (connection.closed) {
                return false;
            }
            original = connection.session;
            detached = connection.detach();
        }
        if (original != null) {
            try {
                access.stopMetrics(original);
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "Metric shutdown failed");
            }
        }
        disconnect(detached);
        return true;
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
            Connection connection = ctx.attribute(HANDLE);
            var result = access.connect(ctx.header("X-Device-Id"), token, () -> reject(ctx),
                    permission -> connection.notifyState(ctx, permission));
            if (result.isEmpty()) {
                reject(ctx);
                return;
            }
            var session = result.get();
            if (!connection.attach(session)) {
                disconnect(session);
                return;
            }
            connection.send(ctx, JSON.writeValueAsString(Map.of("type", "connected", "deviceId", session.deviceId(),
                    "sessionId", session.sessionId(), "metricCapabilities", access.metricCapabilities(session))),
                    true, connection::welcomeSent);
        } catch (IOException | RuntimeException failure) {
            internalError(ctx);
        }
    }

    // 仅这三个直接字段需要精确小数。其余浮点 token 保留非整数类型供结构校验，
    // 不转换扩展字段的指数；语法、嵌套和重复键仍由原解析器检查。
    private static JsonNode readFrame(String message) throws IOException {
        try (var parser = new JsonParserDelegate(JSON.createParser(message)) {
            @Override
            public BigDecimal getDecimalValue() throws IOException {
                return switch (getParsingContext().pathAsPointer().toString()) {
                    case "/metrics/cpuPercent", "/metrics/networkRxBytesPerSec", "/metrics/networkTxBytesPerSec" ->
                            decimal(getText());
                    default -> BigDecimal.ZERO;
                };
            }
        }) {
            return FRAMES.readTree(parser);
        }
    }

    private static BigDecimal decimal(String token) {
        // 零的指数无需落在 BigDecimal 的 scale 范围内。
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            if (ch == 'e' || ch == 'E') {
                break;
            }
            if (ch >= '1' && ch <= '9') {
                return new BigDecimal(token);
            }
        }
        return BigDecimal.ZERO;
    }

    private void message(WsMessageContext ctx) {
        long receivedNanos = System.nanoTime();
        Instant receivedAt = Instant.now();
        try {
            Connection connection = ctx.attribute(HANDLE);
            Session session = connection.session;
            JsonNode body;
            try {
                body = readFrame(ctx.message());
            } catch (NumberFormatException | ArithmeticException invalidExponent) {
                reject(ctx);
                return;
            }
            if (session == null || body == null
                    || !session.deviceId().equals(body.path("deviceId").textValue())
                    || !session.sessionId().toString().equals(body.path("sessionId").textValue())) {
                reject(ctx);
                return;
            }
            if ("metric.sample".equals(body.path("type").textValue())) {
                if (!connection.acknowledged) {
                    reject(ctx);
                    return;
                }
                CpuSample point;
                try {
                    point = parseMetric(session, body, receivedAt);
                } catch (IllegalArgumentException | DateTimeException invalid) {
                    reject(ctx);
                    return;
                }
                if (!connection.replies.tryAcquire()) {
                    close(ctx, 1011, "Write stalled");
                    return;
                }
                access.metric(session, point, receivedNanos).whenComplete((result, failure) -> {
                    if (connection.session != session) {
                        return;
                    }
                    if (failure != null) {
                        internalError(ctx);
                        return;
                    }
                    if (result == null) {
                        internalError(ctx);
                        return;
                    }
                    if (result.status() == DeviceAccess.MetricResult.REJECTED) {
                        reject(ctx);
                        return;
                    }
                    try {
                        var ack = new HashMap<String, Object>(Map.of("type", "metricAck", "sessionId",
                                session.sessionId(), "sequence", point.sequence(), "status", result.status()));
                        if (result.permission() != null) {
                            ack.put("state", result.permission().state());
                            ack.put("epoch", result.permission().epoch());
                        }
                        connection.send(ctx, JSON.writeValueAsString(ack), false, connection.replies::release);
                    } catch (IOException | RuntimeException error) {
                        internalError(ctx);
                    }
                });
            } else if (body.size() == 3 && "heartbeat".equals(body.path("type").textValue())) {
                connection.offer(ctx, new PendingHeartbeat(session, receivedAt, receivedNanos));
            } else {
                reject(ctx);
            }
        } catch (RejectedExecutionException full) {
            busy(ctx);
        } catch (IOException invalid) {
            reject(ctx);
        } catch (RuntimeException failure) {
            internalError(ctx);
        }
    }

    private static CpuSample parseMetric(Session session, JsonNode body, Instant receivedAt) {
        var version = body.path("version");
        var epoch = body.path("epoch");
        var sequence = body.path("sequence");
        var metrics = body.path("metrics");
        var reasons = body.path("missingReasons");
        String sampled = body.path("sampledAt").textValue();
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 2
                || !epoch.isIntegralNumber() || !epoch.canConvertToLong() || epoch.longValue() <= 0
                || !sequence.isIntegralNumber() || !sequence.canConvertToLong() || !metrics.isObject()
                || sampled == null || !sampled.endsWith("Z") || (!reasons.isMissingNode() && !reasons.isObject())) {
            throw new IllegalArgumentException();
        }
        var value = metrics.get("cpuPercent");
        var reason = reasons.get("cpuPercent");
        if ((value != null && !value.isNumber()) || (reason != null && !reason.isTextual())) {
            throw new IllegalArgumentException();
        }
        return new CpuSample(session.deviceId(), session.sessionId().toString(), sequence.longValue(),
                Instant.parse(sampled), receivedAt, measurement(value, MAX_CPU),
                reason == null ? null : CpuSample.Missing.valueOf(reason.textValue()), epoch.longValue(),
                parseMemory(metrics, reasons), parseHost(metrics, reasons));
    }

    private static HostMetrics parseHost(JsonNode values, JsonNode reasons) {
        for (String key : List.of("diskUsedPercent", "network", "tcp")) {
            if (values.has(key) || reasons.has(key)) {
                throw new IllegalArgumentException();
            }
        }
        if (values.has("disk") || reasons.has("diskTotalBytes") || reasons.has("diskAvailableBytes")) {
            throw new IllegalArgumentException();
        }
        Long total = bytes(values.get("diskTotalBytes"));
        Long available = bytes(values.get("diskAvailableBytes"));
        var diskMissing = reason(reasons.get("disk"), HostMetrics.Missing.class);
        var disk = total == null && available == null && diskMissing == null ? null
                : new HostMetrics.Disk(total, available, diskMissing);

        var rx = rate(values, reasons, "networkRxBytesPerSec");
        var tx = rate(values, reasons, "networkTxBytesPerSec");
        if ((rx == null) != (tx == null)) {
            throw new IllegalArgumentException();
        }
        var network = rx == null ? null : new HostMetrics.Network(rx, tx);

        Long count = bytes(values.get("tcpEstablished"));
        var tcpMissing = reason(reasons.get("tcpEstablished"), HostMetrics.Missing.class);
        var tcp = count == null && tcpMissing == null ? null : new HostMetrics.Tcp(count, tcpMissing);
        return new HostMetrics(disk, network, tcp);
    }

    private static HostMetrics.Rate rate(JsonNode values, JsonNode reasons, String key) {
        var value = values.get(key);
        if (value != null && !value.isNumber()) {
            throw new IllegalArgumentException();
        }
        var missing = reason(reasons.get(key), CpuSample.Missing.class);
        return value == null && missing == null ? null
                : new HostMetrics.Rate(measurement(value, null), missing);
    }

    // 先比较原始十进制数，避免越界值在舍入后变成合法端点。
    private static Double measurement(JsonNode value, BigDecimal maximum) {
        if (value == null) {
            return null;
        }
        var exact = value.decimalValue();
        if (exact.signum() < 0 || maximum != null && exact.compareTo(maximum) > 0) {
            throw new IllegalArgumentException();
        }
        double result = exact.doubleValue();
        if (!Double.isFinite(result) || result == 0 && exact.signum() != 0) {
            throw new IllegalArgumentException();
        }
        return result;
    }

    private static <T extends Enum<T>> T reason(JsonNode node, Class<T> type) {
        if (node == null) {
            return null;
        }
        if (!node.isTextual()) {
            throw new IllegalArgumentException();
        }
        return Enum.valueOf(type, node.textValue());
    }

    private static Memory parseMemory(JsonNode metrics, JsonNode reasons) {
        if (metrics.has("memoryUsedPercent") || reasons.has("memoryUsedPercent") || metrics.has("memory")
                || reasons.has("memoryTotalBytes")) {
            throw new IllegalArgumentException();
        }
        Long total = bytes(metrics.get("memoryTotalBytes"));
        Long available = bytes(metrics.get("memoryAvailableBytes"));
        String key = total == null ? "memory" : "memoryAvailableBytes";
        if (reasons.has(total == null ? "memoryAvailableBytes" : "memory")) {
            throw new IllegalArgumentException();
        }
        var reason = reasons.get(key);
        if (reason != null && !reason.isTextual()) {
            throw new IllegalArgumentException();
        }
        return new Memory(total, available, reason == null ? null : Memory.Missing.valueOf(reason.textValue()));
    }

    private static Long bytes(JsonNode value) {
        if (value == null) {
            return null;
        }
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new IllegalArgumentException();
        }
        return value.longValue();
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
            DeviceAccess.Permission permission;
            try {
                permission = access.heartbeatPermission(session, beat.receivedAt(), beat.receivedNanos()).orElse(null);
            } finally {
                if (connection.finish()) {
                    disconnect(session);
                }
            }
            if (connection.session != session) {
                return;
            }
            if (permission == null || permission.state() == DeviceAccess.State.REVOKED) {
                reject(ctx);
                return;
            }
            String ack = JSON.writeValueAsString(Map.of("type", "heartbeatAck", "state", permission.state(),
                    "epoch", permission.epoch()));
            connection.send(ctx, ack, true, () -> {
                try {
                    connection.sent(ctx);
                } catch (RejectedExecutionException full) {
                    busy(ctx);
                }
            });
        } catch (IOException | RuntimeException failure) {
            internalError(ctx);
        }
    }

    private void internalError(WsContext ctx) {
        close(ctx, 1011, "Connection failed");
    }

    private void busy(WsContext ctx) {
        close(ctx, 1013, "Server busy");
    }

    private void reject(WsContext ctx) {
        close(ctx, 1008, "Session rejected");
    }

    private void close(WsContext ctx, int code, String reason) {
        if (disconnect(ctx)) {
            ctx.closeSession(code, reason);
        }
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
