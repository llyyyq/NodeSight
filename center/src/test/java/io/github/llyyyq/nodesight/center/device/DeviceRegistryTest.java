package io.github.llyyyq.nodesight.center.device;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static io.github.llyyyq.nodesight.center.device.DeviceAccess.State.*;
import static org.junit.jupiter.api.Assertions.*;

class DeviceRegistryTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00.123456789Z");

    @TempDir
    Path directory;

    private Path database() {
        return directory.resolve("devices.db");
    }

    private DeviceRegistry at(Instant time) {
        return DeviceRegistry.open(database(), Clock.fixed(time, ZoneOffset.UTC));
    }

    @Test
    void d01StrictExpiryAndCancellationSurviveReopen() {
        DeviceRegistry.Invitation early;
        DeviceRegistry.Invitation late;
        DeviceRegistry.Invitation cancelled;
        try (var registry = at(START)) {
            early = registry.issue("one");
            late = registry.issue("two");
            cancelled = registry.issue("three");
            assertEquals(START.plusSeconds(600), early.expiresAt());
            assertTrue(registry.cancel(cancelled.id()));
            assertFalse(registry.cancel(cancelled.id()));
        }
        try (var registry = at(early.expiresAt().minusNanos(1))) {
            assertTrue(registry.bind(cancelled.code(), "linux", List.of()).isEmpty());
            assertTrue(registry.bind(early.code(), "linux", List.of()).isPresent());
        }
        try (var registry = at(late.expiresAt())) {
            assertTrue(registry.bind(late.code(), "linux", List.of()).isEmpty());
            assertEquals(1, registry.devices().size());
        }
    }

    @Test
    void d01InvalidInputDoesNotConsumeCodeAndSameAliasesStayIndependent() {
        try (var registry = at(START)) {
            var ticket = registry.issue("same");
            var code = ticket.code();
            assertTrue(registry.bind(code, "Linux", List.of()).isEmpty());
            assertTrue(registry.bind(code, "linux", Collections.nCopies(17, "cpu")).isEmpty());
            for (String invalid : List.of("", "1abc", "x y", "é", "CPU", "a".repeat(33))) {
                assertTrue(registry.bind(code, "linux", List.of(invalid)).isEmpty());
            }
            var caps = List.of("cpu.v1", "io_0-r");
            var first = registry.bind(code, "linux", caps);
            assertTrue(first.isPresent());
            assertTrue(registry.bind(code, "linux", caps).isEmpty());
            assertFalse(registry.cancel(ticket.id()));
            var second = registry.bind(registry.issue("same").code(), "windows", List.of()).orElseThrow();
            assertNotEquals(first.get().deviceId(), second.deviceId());
            assertFalse(registry.accepts(first.get().deviceId(), second.credential()));
            assertEquals(2, registry.devices().size());
            assertTrue(registry.rename(first.get().deviceId(), "renamed"));
            var device = registry.devices().stream().filter(d -> d.alias().equals("renamed")).findFirst().orElseThrow();
            assertEquals(caps, device.capabilities());
            assertEquals("linux", device.platform());
            assertEquals(START, device.firstSeenAt());
        }
    }

    @Test
    void d01ConcurrentRedemptionAcrossConnectionsHasOneWinner() throws Exception {
        try (var one = at(START); var two = at(START); var pool = Executors.newFixedThreadPool(2)) {
            var code = one.issue("same").code();
            var start = new CountDownLatch(1);
            var a = pool.submit(() -> {
                start.await();
                return one.bind(code, "windows", List.of()).isPresent();
            });
            var b = pool.submit(() -> {
                start.await();
                return two.bind(code, "linux", List.of()).isPresent();
            });
            start.countDown();
            assertNotEquals(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
            assertEquals(1, one.devices().size());
        }
    }

    @Test
    void d04PauseResumeAndRevocationPersistAcrossRestart() {
        DeviceAccess.Registration registration;
        try (var registry = at(START)) {
            var result = registry.bind(registry.issue("one").code(), "linux", List.of());
            assertTrue(result.isPresent());
            registration = result.get();
            assertTrue(registry.pause(registration.deviceId()));
        }
        var id = registration.deviceId();
        var key = registration.credential();
        try (var registry = at(START)) {
            assertTrue(registry.accepts(id, key));
            var closes = new AtomicInteger();
            var session = registry.connect(id, key, closes::incrementAndGet).orElseThrow();
            assertEquals(PAUSED, registry.heartbeat(session).orElseThrow());
            assertTrue(registry.resume(id));
            assertEquals(ACTIVE, registry.heartbeat(session).orElseThrow());
            assertEquals(START, registry.devices().getFirst().lastHeartbeatAt());
            assertTrue(registry.revoke(id));
            assertEquals(1, closes.get());
            assertTrue(registry.heartbeat(session).isEmpty());
            assertNull(registry.devices().getFirst().lastHeartbeatAt());
            assertFalse(registry.resume(id));
        }
        try (var registry = at(START)) {
            assertEquals(REVOKED, registry.devices().getFirst().state());
            assertFalse(registry.accepts(id, key));
            assertTrue(registry.connect(id, key, () -> {}).isEmpty());
        }
    }

    @Test
    void d01FailedInsertRollsBackConsumption() throws Exception {
        try (var registry = at(START)) {
            var code = registry.issue("one").code();
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + database());
                 var sql = db.createStatement()) {
                sql.execute("""
                        CREATE TRIGGER fail_insert BEFORE INSERT ON devices
                        BEGIN SELECT RAISE(ABORT, 'simulated write failure'); END
                        """);
                assertThrows(IllegalStateException.class, () -> registry.bind(code, "linux", List.of()));
                assertTrue(registry.devices().isEmpty());
                sql.execute("DROP TRIGGER fail_insert");
            }
            assertTrue(registry.bind(code, "linux", List.of()).isPresent());
        }
    }

    @Test
    void d01SecretsStayOutOfStorageAndStringRepresentations() throws Exception {
        try (var registry = DeviceRegistry.open(database())) {
            var invitation = registry.issue("one");
            assertTrue(invitation.code().matches("[A-Za-z0-9_-]{22,}"));
            assertFalse(invitation.toString().contains(invitation.code()));
            assertAbsentFromFiles(invitation.code());
            var registration = registry.bind(invitation.code(), "windows", List.of()).orElseThrow();
            assertTrue(registration.credential().matches("[A-Za-z0-9_-]{43}"));
            assertFalse(registration.toString().contains(registration.credential()));
            assertFalse(registry.devices().toString().contains(registration.credential()));
            assertAbsentFromFiles(registration.credential());
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + database());
                 var sql = db.createStatement(); var row = sql.executeQuery("PRAGMA journal_mode")) {
                assertTrue(row.next());
                assertEquals("wal", row.getString(1));
                try (var query = db.createStatement(); var version = query.executeQuery("SELECT sqlite_version()")) {
                    assertTrue(version.next());
                    System.out.println("sqlite_version=" + version.getString(1));
                }
            }
        }
    }

    private void assertAbsentFromFiles(String secret) throws Exception {
        try (var files = Files.list(directory)) {
            for (var file : files.toList()) {
                assertFalse(Files.readString(file, StandardCharsets.ISO_8859_1).contains(secret));
            }
        }
    }

    @Test
    void d03FailedAuthenticationCannotTakeOverAndOldDisconnectCannotClearReplacement() throws Exception {
        try (var registry = at(START); var pool = Executors.newSingleThreadExecutor()) {
            var registration = registry.bind(registry.issue("one").code(), "linux", List.of());
            assertTrue(registration.isPresent());
            var id = registration.get().deviceId();
            var key = registration.get().credential();
            var old = new AtomicReference<DeviceSessions.Session>();
            var closed = new AtomicInteger();
            old.set(registry.connect(id, key, () -> {
                closed.incrementAndGet();
                assertDoesNotThrow(() -> pool.submit(() -> registry.disconnect(old.get())).get(3, TimeUnit.SECONDS));
            }).orElseThrow());
            assertTrue(registry.accepts(id, key));
            assertTrue(registry.connect(id, "wrong", () -> {}).isEmpty());
            assertEquals(0, closed.get());
            assertTrue(registry.heartbeat(old.get()).isPresent());
            var current = registry.connect(id, key, () -> {}).orElseThrow();
            assertEquals(1, closed.get());
            assertTrue(registry.heartbeat(old.get()).isEmpty());
            assertEquals(ACTIVE, registry.heartbeat(current).orElseThrow());
            registry.disconnect(current);
            assertEquals(START, registry.devices().getFirst().lastHeartbeatAt());
        }
    }

    @Test
    void d04RevokeDuringReplacementClosesBothAndRejectsPrecheckedCredential() throws Exception {
        try (var registry = at(START); var pool = Executors.newFixedThreadPool(2)) {
            var registration = registry.bind(registry.issue("one").code(), "linux", List.of());
            assertTrue(registration.isPresent());
            var id = registration.get().deviceId();
            var key = registration.get().credential();
            var closing = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var closed = new AtomicInteger();
            var first = registry.connect(id, key, () -> {
                closing.countDown();
                assertDoesNotThrow(() -> assertTrue(release.await(5, TimeUnit.SECONDS)));
            }).orElseThrow();
            assertTrue(registry.accepts(id, key));
            var next = pool.submit(() -> registry.connect(id, key, closed::incrementAndGet));
            try {
                assertTrue(closing.await(3, TimeUnit.SECONDS));
                assertTrue(pool.submit(() -> registry.revoke(id)).get(3, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
            assertTrue(next.get(3, TimeUnit.SECONDS).isEmpty());
            assertEquals(1, closed.get());
            assertTrue(registry.heartbeat(first).isEmpty());
            assertTrue(registry.connect(id, key, () -> {}).isEmpty());
        }
    }

    @Test
    void d03HeartbeatDoesNotWaitForUnrelatedBindingTransaction() throws Exception {
        var writing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var binder = new AtomicReference<Thread>();
        var clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return Clock.fixed(START, zone);
            }

            @Override
            public Instant instant() {
                if (Thread.currentThread() == binder.get()) {
                    writing.countDown();
                    assertDoesNotThrow(() -> assertTrue(release.await(5, TimeUnit.SECONDS)));
                }
                return START;
            }
        };
        try (var registry = DeviceRegistry.open(database(), clock); var pool = Executors.newFixedThreadPool(4)) {
            var first = registry.bind(registry.issue("one").code(), "linux", List.of()).orElseThrow();
            var session = registry.connect(first.deviceId(), first.credential(), () -> {}).orElseThrow();
            assertTrue(registry.heartbeat(session).isPresent());
            var other = registry.bind(registry.issue("other").code(), "linux", List.of()).orElseThrow();
            var departing = registry.connect(other.deviceId(), other.credential(), () -> {}).orElseThrow();
            var code = registry.issue("two").code();
            var binding = pool.submit(() -> {
                binder.set(Thread.currentThread());
                return registry.bind(code, "windows", List.of());
            });
            try {
                assertTrue(writing.await(3, TimeUnit.SECONDS));
                var beat = pool.submit(() -> registry.heartbeat(session));
                assertDoesNotThrow(() -> assertEquals(ACTIVE, beat.get(2, TimeUnit.SECONDS).orElseThrow()));
                var upgrade = pool.submit(() -> registry.accepts(first.deviceId(), first.credential()));
                var takeover = pool.submit(() -> registry.connect(first.deviceId(), first.credential(), () -> {}));
                var detach = pool.submit(() -> registry.disconnect(departing));
                assertAll(
                        () -> assertTrue(assertDoesNotThrow(() -> upgrade.get(1, TimeUnit.SECONDS), "upgrade")),
                        () -> assertTrue(assertDoesNotThrow(() -> takeover.get(1, TimeUnit.SECONDS), "takeover").isPresent()),
                        () -> assertDoesNotThrow(() -> detach.get(1, TimeUnit.SECONDS), "disconnect"));
                assertTrue(registry.heartbeat(departing).isEmpty());
                assertTrue(registry.heartbeat(session).isEmpty());
            } finally {
                release.countDown();
            }
            assertTrue(binding.get(3, TimeUnit.SECONDS).isPresent());
        }
    }

    @Test
    void d01ConcurrentCancellationAndRedemptionCannotBothSucceed() throws Exception {
        try (var one = at(START); var two = at(START); var pool = Executors.newFixedThreadPool(2)) {
            var ticket = one.issue("one");
            var start = new CountDownLatch(1);
            var cancel = pool.submit(() -> {
                start.await();
                return one.cancel(ticket.id());
            });
            var bind = pool.submit(() -> {
                start.await();
                return two.bind(ticket.code(), "linux", List.of()).isPresent();
            });
            start.countDown();
            boolean bound = bind.get(5, TimeUnit.SECONDS);
            assertNotEquals(bound, cancel.get(5, TimeUnit.SECONDS));
            assertEquals(bound ? 1 : 0, one.devices().size());
            assertTrue(one.bind(ticket.code(), "linux", List.of()).isEmpty());
        }
    }
}
