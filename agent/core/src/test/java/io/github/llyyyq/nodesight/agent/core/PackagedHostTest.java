package io.github.llyyyq.nodesight.agent.core;

import io.github.llyyyq.nodesight.agent.core.PackagedCpuTest.Center;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import static io.github.llyyyq.nodesight.agent.core.PackagedCpuTest.field;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "nodesight.packagedHost", matches = "true")
class PackagedHostTest {
    private record Target(String key) {}

    private static final List<String> ALL = List.of("cpu", "memory", "disk", "network", "tcp");
    private static final List<String> SERIES = List.of("metric", "memory", "disk", "networkRx", "networkTx", "tcp");
    private final BindingStore<Target, Target> store = new BindingStore<>("windows",
            f -> new Target(f.text("key")), f -> new Target(f.text("key")));
    private final Target volume = new Target("volume-id");
    private final Target card = new Target("card-id");
    private final AtomicInteger volumes = new AtomicInteger();
    private final AtomicInteger adapters = new AtomicInteger();
    private final AtomicInteger capacityReads = new AtomicInteger();
    private volatile String mounted = volume.key();
    private int diskChecks, menus, cardChecks;
    private volatile boolean resumedSources;
    private int ticks;

    private final AgentPlatform.Disk<Target> disk = new AgentPlatform.Disk<>() {
        public Target bindSystem() { return fail("Unexpected default volume"); }

        public Target bind(String input) {
            assertEquals("test-root", input);
            diskChecks++;
            return volume;
        }

        public String displayName(Target target) { return "test-root"; }

        public DiskSampler reopen(Target target) {
            assertEquals(volume, target);
            volumes.incrementAndGet();
            return DiskSampler.reopen(new DiskSampler.Source() {
                public String identity() { return mounted; }

                public DiskSampler.Value capacity(String id) {
                    capacityReads.incrementAndGet();
                    return new DiskSampler.Value(500, resumedSources ? 50 : 0);
                }
            });
        }
    };

    private final AgentPlatform.Network<Target> network = new AgentPlatform.Network<>() {
        public Map<String, Target> candidates() {
            menus++;
            return Map.of("beta", card, "alpha", new Target("other"));
        }

        public Target bind(String name) {
            assertEquals("beta", name);
            cardChecks++;
            return card;
        }

        public NetworkSampler reopen(Target target) {
            assertEquals(card, target);
            adapters.incrementAndGet();
            var identity = new NetworkSampler.Identity() {};
            var counter = new AtomicInteger();
            // 仅合成计数器时钟按五秒步进，真实上报周期仍由 Channel 控制。
            return new NetworkSampler(() -> {
                int n = counter.incrementAndGet();
                return new NetworkSampler.Reading(identity, new NetworkSampler.Octets((resumedSources ? 20L : 10L) * n),
                        new NetworkSampler.Octets((resumedSources ? 45L : 35L) * n));
            }, () -> TimeUnit.SECONDS.toNanos(5L * counter.get()));
        }
    };

    private final AgentPlatform<Target, Target> platform = new AgentPlatform<>("windows", store,
            () -> new CpuSampler.Counters(1, ++ticks, ticks * (resumedSources ? 1L : 3L)),
            () -> new MemorySampler.Value(100, resumedSources ? 50 : 75),
            disk, network, (ipv6, expired) -> new TcpSampler.Value(ipv6 ? 3 : (resumedSources ? 4 : 2)));

    private String bind(Center center, String url, Path cert, Path data) throws Exception {
        var ticket = Pattern.compile("\\bcode=(\\S+)").matcher(center.command("issue host-flow"));
        assertTrue(ticket.find(), "Invitation unavailable");
        var code = ticket.group(1).toCharArray();
        var output = new StringBuilder();
        var console = new AgentConsole() {
            int step;

            public void print(String text) { output.append(text); }

            public String line() {
                return switch (++step) {
                    case 1 -> "test-root";
                    case 2 -> {
                        assertTrue(output.toString().contains("1. alpha\n2. beta\n"));
                        yield "2";
                    }
                    case 3 -> {
                        assertEquals(1, diskChecks);
                        assertEquals(1, menus);
                        assertEquals(0, cardChecks);
                        assertTrue(output.toString().contains("已选卷 test-root\n"));
                        assertTrue(output.toString().contains("已选网卡 beta\n"));
                        assertTrue(output.toString().contains(ALL.toString()));
                        yield "YES";
                    }
                    default -> fail("Unexpected prompt");
                };
            }

            public char[] secret() {
                assertEquals(3, step);
                assertEquals(2, diskChecks);
                assertEquals(1, cardChecks);
                assertFalse(Files.exists(Binding.destination(data)));
                return code;
            }
        };
        var args = new String[]{"bind", data.toString(), url, cert.toString(), "--memory", "--disk", "--network", "--tcp"};
        assertEquals(0, Agent.start(args, platform, console));
        var saved = store.load(data);
        assertEquals(ALL, saved.binding().capabilities());
        assertEquals(volume, saved.disk());
        assertEquals(card, saved.network());
        assertFalse(output.toString().contains(ticket.group(1)));
        assertFalse(output.toString().contains(saved.binding().credential()));
        return saved.binding().deviceId();
    }

    private static void values(String row, boolean initial, boolean changed) {
        var fields = List.of(row.split(" "));
        var readings = initial
                ? List.of("cpuPercent=75.0", "memoryAvailableBytes=75", "memoryUsedPercent=25.0",
                        "networkRxBytesPerSec=2.0", "networkTxBytesPerSec=7.0", "tcpEstablished=5")
                : List.of("cpuPercent=50.0", "memoryAvailableBytes=50", "memoryUsedPercent=50.0",
                        "networkRxBytesPerSec=4.0", "networkTxBytesPerSec=9.0", "tcpEstablished=7");
        for (var token : readings) {
            assertTrue(fields.contains(token), token);
        }
        assertTrue(fields.containsAll(List.of("memoryTotalBytes=100", "memoryMissing=-",
                "networkRxMissing=-", "networkTxMissing=-", "tcpMissing=-")));
        var diskFields = changed ? List.of("diskTotalBytes=-", "diskAvailableBytes=-", "diskMissing=UNAVAILABLE")
                : List.of("diskTotalBytes=500", "diskAvailableBytes=" + (initial ? 0 : 50), "diskMissing=-");
        assertTrue(fields.containsAll(diskFields), "Unexpected disk fields");
    }

    private static void live(Center center, String id, String status, String point) throws Exception {
        var rows = center.command("list").lines().filter(line -> line.startsWith("deviceId=" + id + " ")).toList();
        assertEquals(1, rows.size());
        var row = rows.getFirst();
        assertEquals("ACTIVE", field(row, "state"));
        assertEquals("ONLINE", field(row, "heartbeatStatus"));
        for (var series : SERIES) {
            assertEquals(status, field(row, series + "Status"), series);
        }
        for (var key : List.of("lastMetricAt", "lastMemoryAt", "lastDiskAt", "lastNetworkRxAt", "lastNetworkTxAt", "lastTcpAt")) {
            assertEquals(field(point, "receivedAt"), field(row, key), key);
        }
        values(row, field(point, "sequence").equals("1"), false);
    }

    private static List<String> points(Center center, String id, int count) throws Exception {
        String command = "history " + id + " 15";
        center.await(command, rows -> Integer.parseInt(field(rows, "samples")) >= count, "host point " + count);
        var rows = center.command(command).lines().filter(line -> line.startsWith("sessionId=")).toList();
        assertEquals(count, rows.size());
        return rows;
    }

    private static String check(String row, int sequence, boolean boundary, boolean changed) {
        assertEquals(Integer.toString(sequence), field(row, "sequence"));
        assertEquals("-", field(row, "missing"));
        values(row, sequence == 1 && !changed, changed);
        for (var gap : List.of("gap", "memoryGap", "diskGap", "networkRxGap", "networkTxGap", "tcpGap")) {
            assertEquals(Boolean.toString(boundary || changed && gap.equals("diskGap")), field(row, gap), gap);
        }
        return field(row, "sessionId");
    }

    @Test
    @Timeout(110)
    void d01ToD04HostFlow(@TempDir Path temp) throws Exception {
        var fixture = new PackagedCpuTest();
        fixture.temp = Files.createDirectory(temp.resolve("private"));
        var acl = Files.getFileAttributeView(fixture.temp, AclFileAttributeView.class);
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT).build()));
        var cert = fixture.generateCertificate();
        var data = fixture.temp.resolve("agent");
        var run = new FutureTask<>(() -> Agent.start(new String[]{"run", data.toString()}, platform, null));
        var thread = Thread.ofPlatform().daemon().unstarted(run);
        try {
            String id;
            int port;
            List<String> before;
            String session;
            try (var center = fixture.new Center(0)) {
                String url = center.line();
                port = Binding.target(url).getPort();
                id = bind(center, url, cert, data);
                thread.start();
                var first = points(center, id, 1).getFirst();
                session = check(first, 1, false, false);
                live(center, id, "FRESH", first);
                center.change("pause", id);
                resumedSources = true;
                Instant resume = Instant.now();
                center.change("resume", id);
                live(center, id, "STALE", first);
                var resumed = points(center, id, 2);
                assertTrue(first.equals(resumed.getFirst()));
                var second = resumed.getLast();
                assertEquals(session, check(second, 2, true, false));
                var sampled = Instant.parse(field(second, "sampledAt"));
                assertFalse(sampled.isBefore(resume.plusSeconds(5)), "Early sample after resume");
                var interval = Duration.between(Instant.parse(field(first, "receivedAt")),
                        Instant.parse(field(second, "receivedAt")));
                assertTrue(interval.compareTo(Duration.ofSeconds(10)) <= 0, "Time gap masks epoch change");
                live(center, id, "FRESH", second);

                mounted = "replacement";
                before = points(center, id, 3);
                assertEquals(session, check(before.getLast(), 3, false, true));
                assertEquals(2, capacityReads.get());
                center.quit();
            }
            // 已观测换卷后，即使原标识回归，重连也不能重新认领。
            mounted = volume.key();
            try (var center = fixture.new Center(port)) {
                assertEquals(port, Binding.target(center.line()).getPort());
                var after = points(center, id, 4);
                assertTrue(before.equals(after.subList(0, 3)), "History changed across restart");
                assertNotEquals(session, check(after.getLast(), 1, true, true));
                assertEquals(1, volumes.get());
                assertEquals(1, adapters.get());
                assertEquals(2, capacityReads.get());
                assertFalse(run.isDone());
                center.change("revoke", id);
                assertEquals(1, run.get(12, TimeUnit.SECONDS));
            }
        } finally {
            if (thread.isAlive()) {
                thread.interrupt();
                thread.join(Duration.ofSeconds(12));
            }
            assertFalse(thread.isAlive(), "Agent did not stop");
        }
    }
}
