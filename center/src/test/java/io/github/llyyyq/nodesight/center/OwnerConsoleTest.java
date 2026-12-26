package io.github.llyyyq.nodesight.center;

import io.github.llyyyq.nodesight.center.telemetry.CpuSample;
import io.github.llyyyq.nodesight.center.telemetry.Memory;
import io.github.llyyyq.nodesight.center.telemetry.HostMetrics;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import io.github.llyyyq.nodesight.center.device.DeviceRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class OwnerConsoleTest {
    @TempDir
    Path directory;

    @Test
    void cpuCommandsShowMissingAndValidateHistoryWindow() {
        try (var registry = open()) {
            var id = registry.bind(registry.issue("one").code(), "linux", List.of("cpu")).orElseThrow().deviceId();
            var text = commands(registry, "list\nhistory " + id + "\nhistory " + id + " 1440");
            assertTrue(text.contains("cpuPercent=- lastMetricAt=- metricStatus=MISSING droppedSamples=0"));
            assertEquals(2, text.lines().filter(line -> line.equals("samples=0")).count());
            for (String bad : List.of("0", "-1", "1441", "xxx")) {
                assertTrue(commands(registry, "history " + id + " " + bad).startsWith("error"));
            }
        }
    }

    @Test
    void cpuHistoryShowsShortPauseAsGapAfterRestart() throws Exception {
        String id;
        try (var registry = open()) {
            var device = registry.bind(registry.issue("one").code(), "linux",
                    List.of("cpu", "memory", "disk", "network", "tcp")).orElseThrow();
            id = device.deviceId();
            var session = registry.connect(id, device.credential(), () -> {}).orElseThrow();
            registry.heartbeat(session);
            var now = java.time.Instant.now().minusSeconds(30);
            var zero = new HostMetrics.Rate(0d, null);
            var host = new HostMetrics(new HostMetrics.Disk(1L, 0L, null), new HostMetrics.Network(zero, zero),
                    new HostMetrics.Tcp(0L, null));
            registry.metric(session, new CpuSample(id, session.sessionId().toString(), 1,
                    now, now.minusSeconds(1), 0d, null, 1, new Memory(8L, 0L, null), host), System.nanoTime()).get();
            assertTrue(registry.pause(id));
            assertTrue(registry.resume(id));
            registry.metric(session, new CpuSample(id, session.sessionId().toString(), 2,
                    now, now, 20d, null, 3, new Memory(8L, 8L, null), host), System.nanoTime()).get();
            registry.metric(session, new CpuSample(id, session.sessionId().toString(), 3,
                    now, now.plusSeconds(10), 20d, null, 3, Memory.NONE, host), System.nanoTime()).get();
            registry.metric(session, new CpuSample(id, session.sessionId().toString(), 4,
                    now, now.plusSeconds(20).plusNanos(1), 20d, null, 3, Memory.NONE, host), System.nanoTime()).get();
            var next = registry.connect(id, device.credential(), () -> {}).orElseThrow();
            registry.heartbeat(next);
            registry.metric(next, new CpuSample(id, next.sessionId().toString(), 1,
                    now, now.plusSeconds(21), 20d, null, 1, Memory.NONE, host), System.nanoTime()).get();
        }
        try (var registry = open()) {
            var lines = commands(registry, "history " + id);
            var rows = lines.lines().filter(line -> line.startsWith("sessionId=")).toList();
            assertEquals(5, rows.size());
            for (String key : List.of("diskGap", "networkRxGap", "networkTxGap", "tcpGap")) {
                for (int i = 0; i < rows.size(); i++) {
                    assertTrue(rows.get(i).contains(key + "=" + (i != 0 && i != 2)));
                }
            }
            assertTrue(lines.contains("memoryUsedPercent=0.0 memoryMissing=- memoryGap=true"));
            assertTrue(lines.contains("memoryUsedPercent=100.0 memoryMissing=- memoryGap=false"));
            assertTrue(lines.contains("cpuPercent=0.0 missing=- skew=false gap=false"));
            assertTrue(lines.contains("cpuPercent=20.0 missing=- skew=false gap=true"));
        }
    }

    @Test
    void cpuHistoryShowsReceiptSkewMissingAndReconnectGap() throws Exception {
        try (var registry = open()) {
            var device = registry.bind(registry.issue("one").code(), "linux", List.of("cpu")).orElseThrow();
            var id = device.deviceId();
            var session = registry.connect(id, device.credential(), () -> {}).orElseThrow();
            registry.heartbeat(session);
            var now = java.time.Instant.now();
            registry.metric(session, new CpuSample(id,
                    session.sessionId().toString(), 1, now.minusSeconds(11), now, 0d, null), System.nanoTime()).get();
            assertTrue(commands(registry, "list").contains("cpuPercent=0.0"));
            var next = registry.connect(id, device.credential(), () -> {}).orElseThrow();
            registry.heartbeat(next);
            registry.metric(next, new CpuSample(id,
                    next.sessionId().toString(), 1, now, now, null,
                    CpuSample.Missing.NO_INTERVAL), System.nanoTime()).get();
            var lines = commands(registry, "list\nhistory " + id);
            assertTrue(lines.contains("metricStatus=MISSING"));
            assertTrue(lines.contains("samples=2"));
            assertTrue(lines.contains("receivedAt=" + now));
            assertTrue(lines.contains("skew=true"));
            assertTrue(lines.contains("missing=NO_INTERVAL skew=false gap=true"));
        }
    }

    private DeviceRegistry open() {
        return DeviceRegistry.open(directory.resolve("owner.db"));
    }

    private String commands(DeviceRegistry registry, String input) {
        var output = new ByteArrayOutputStream();
        try (var out = new PrintStream(output, true, UTF_8)) {
            assertEquals(0, OwnerConsole.run(registry, new ByteArrayInputStream(input.getBytes(UTF_8)), out));
        }
        return output.toString(UTF_8);
    }

    @Test
    void d05HealthIsReadOnlyAndDistinguishesNoSamplesFromZero() {
        try (var registry = open()) {
            var ticket = registry.issue("private");
            var lines = commands(registry, "help\nhealth\nhealth\nhealth extra\n").lines().toList();
            assertEquals(4, lines.size());
            assertTrue(lines.getFirst().contains(" | health | "));
            for (var line : lines.subList(1, 3)) {
                assertTrue(line.contains("activeConnections=0 onlineDevices=0 recoveringDevices=0"));
                assertTrue(line.contains("lastMetricCommittedAt=UNKNOWN"));
                assertTrue(line.contains("pendingMetrics=0 pendingControl=UNKNOWN"));
                assertTrue(line.contains("droppedMetricsTotal=0 storageErrorsTotal=0"));
                assertTrue(line.contains("latency1mCount=0 latency1mAvgMs=UNKNOWN latency1mP95Ms=UNKNOWN latency1mMaxMs=UNKNOWN"));
                assertTrue(line.contains("latency1mTruncated=false"));
                assertTrue(line.contains("activeTasks=UNKNOWN"));
                assertTrue(line.contains("dataMayBeDelayed=false delayReasons=-"));
                assertFalse(line.contains(ticket.code()));
            }
            assertTrue(lines.getLast().startsWith("error"));
            assertTrue(registry.bind(ticket.code(), "linux", List.of("cpu")).isPresent());
        }
    }

    @Test
    void d01IssueDisplaysOneUsableCodeAndQuitStopsReading() {
        try (var registry = open()) {
            var output = commands(registry, "issue 开发 机 01\r\nhelp\nquit\nissue ignored\n");
            var issued = Pattern.compile("(?m)^issued id=([a-f0-9-]{36}) code=([A-Za-z0-9_-]{22}) expiresAt=\\S+$")
                    .matcher(output);
            assertTrue(issued.find());
            var code = issued.group(2);
            assertFalse(issued.find());
            assertEquals(output.indexOf(code), output.lastIndexOf(code));
            var registration = registry.bind(code, "linux", List.of("cpu")).orElseThrow();
            assertEquals("开发 机 01", registry.devices().getFirst().alias());
            var listing = commands(registry, "list");
            assertTrue(listing.contains(registration.deviceId()));
            assertTrue(listing.contains("开发 机 01"));
            assertTrue(listing.contains("linux"));
            assertTrue(listing.contains("cpu"));
            assertFalse(listing.contains(code));
            assertFalse(listing.contains(registration.credential()));
        }
    }

    @Test
    void d01CancelUsesInvitationIdAndEofExits() {
        try (var registry = open()) {
            var ticket = registry.issue("one");
            var output = commands(registry, "cancel " + ticket.id() + "\nlist\n");
            assertTrue(output.contains("ok cancel"));
            assertFalse(output.contains(ticket.code()));
            assertTrue(registry.bind(ticket.code(), "windows", List.of()).isEmpty());
        }
    }

    @Test
    void d04OwnerCommandsChangeOnlyTheSelectedDevice() {
        try (var registry = open()) {
            var first = registry.bind(registry.issue("same").code(), "windows", List.of()).orElseThrow();
            var other = registry.bind(registry.issue("same").code(), "linux", List.of()).orElseThrow();
            var id = first.deviceId();
            var output = commands(registry, "rename " + id + " 办公 电脑\npause " + id + "\nlist\nresume " + id
                    + "\nlist\nrevoke " + id + "\nlist\nresume " + id + "\n");
            assertTrue(output.contains("办公 电脑"));
            for (var state : List.of("PAUSED", "ACTIVE", "REVOKED")) {
                assertTrue(output.lines().anyMatch(line -> line.contains(id) && line.contains("state=" + state)));
            }
            assertTrue(output.contains("unchanged resume"));
            assertFalse(registry.accepts(id, first.credential()));
            assertTrue(registry.accepts(other.deviceId(), other.credential()));
            assertFalse(output.contains(first.credential()));
            assertFalse(output.contains(other.credential()));
        }
    }

    @Test
    void malformedCommandsNeverEchoArgumentsOrPerformActions() {
        try (var registry = open()) {
            var ticket = registry.issue("one");
            var device = registry.bind(ticket.code(), "linux", List.of()).orElseThrow();
            var invalid = List.of("issue  ", "issue a\tb", "issue a\033b", "issue \u202eb", "issue a\u2028b",
                    "issue C:\\private", "issue --credential " + device.credential(), "rename " + device.deviceId(),
                    "revoke " + device.deviceId() + " extra", "quit extra", "list extra", "cancel " + ticket.code(),
                    "issue " + ticket.code(), "rename " + device.deviceId() + " " + device.credential(),
                    "unknown " + device.credential());
            var output = commands(registry, String.join("\n", invalid) + "\nhelp\n");
            assertEquals(invalid.size(), output.lines().filter(line -> line.startsWith("error")).count());
            assertTrue(output.contains("issue"));
            assertTrue(output.contains("quit"));
            assertFalse(output.contains(device.credential()));
            assertFalse(output.contains(ticket.code()));
            assertFalse(output.contains("private"));
            assertTrue(registry.accepts(device.deviceId(), device.credential()));
            assertEquals("one", registry.devices().getFirst().alias());
            for (String unsafe : List.of(ticket.code(), device.credential(), directory.toString())) {
                assertTrue(registry.rename(device.deviceId(), unsafe));
                var listing = commands(registry, "list");
                assertFalse(listing.contains(unsafe));
                assertTrue(listing.contains("alias=<hidden>"));
            }
        }
    }

    @Test
    void storageAndInputFailuresDoNotExposeDetails() {
        try (var registry = open()) {
            registry.close();
            var output = commands(registry, "list\n");
            assertTrue(output.startsWith("error"));
            assertFalse(output.contains(directory.toString()));
            var failing = new InputStream() {
                @Override
                public int read() throws IOException {
                    throw new IOException("sensitive detail");
                }
            };
            var bytes = new ByteArrayOutputStream();
            try (var out = new PrintStream(bytes, true, UTF_8)) {
                assertEquals(1, OwnerConsole.run(registry, failing, out));
            }
            assertFalse(bytes.toString(UTF_8).contains("sensitive"));
        }
    }

    @Test
    void d04ListShowsRecoveryOnlyForActiveDevices() {
        try (var registry = open()) {
            var device = registry.bind(registry.issue("one").code(), "linux", List.of()).orElseThrow();
            var session = registry.connect(device.deviceId(), device.credential(), () -> {}).orElseThrow();
            assertTrue(registry.heartbeat(session).isPresent());
            assertTrue(registry.pause(device.deviceId()));
        }
        try (var registry = open()) {
            var id = registry.devices().getFirst().deviceId();
            var paused = commands(registry, "list");
            assertTrue(paused.contains("state=PAUSED"));
            assertTrue(paused.contains("heartbeatStatus=-"));
            assertTrue(commands(registry, "resume " + id + "\nlist").contains("heartbeatStatus=RECOVERING"));
            var revoked = commands(registry, "revoke " + id + "\nlist");
            assertTrue(revoked.contains("state=REVOKED"));
            assertTrue(revoked.contains("heartbeatStatus=-"));
            assertTrue(revoked.contains("lastHeartbeatAt=-"));
        }
    }
}
