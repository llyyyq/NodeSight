package io.github.llyyyq.nodesight.center;

import io.github.llyyyq.nodesight.center.telemetry.CpuSample;
import io.github.llyyyq.nodesight.center.telemetry.Memory;
import io.github.llyyyq.nodesight.center.telemetry.HostMetrics;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.Reader;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import io.github.llyyyq.nodesight.center.device.DeviceAccess;
import io.github.llyyyq.nodesight.center.device.DeviceRegistry;

/** 仅供启动中心的本机进程使用。输入输出流由启动方持有。 */
final class OwnerConsole {
    private static final String HELP = "issue <别名> | cancel <绑定编号> | list | rename <deviceId> <新别名>"
            + " | pause <deviceId> | resume <deviceId> | revoke <deviceId> | history <deviceId> [minutes] | health | help | quit";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern ALIAS = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} ._()（）-]*");
    // 防止操作者误把独立的绑定码或设备凭据当作别名保存和展示。
    private static final Pattern TOKEN = Pattern.compile(
            "(?<![A-Za-z0-9_-])(?:[A-Za-z0-9_-]{22}|[A-Za-z0-9_-]{43})(?![A-Za-z0-9_-])");

    private OwnerConsole() {}

    static int run(DeviceRegistry registry, InputStream input, PrintStream out) {
        return run(registry, new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()), out);
    }

    static int run(DeviceRegistry registry, Reader input, PrintStream out) {
        return run(registry, input, out, new CenterHealth(registry, () -> null));
    }

    static int run(DeviceRegistry registry, Reader input, PrintStream out, CenterHealth health) {
        var reader = new BufferedReader(input);
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.codePoints().anyMatch(Character::isISOControl)) {
                    out.println("error invalid command");
                } else {
                    String command = line.trim();
                    if (command.equals("quit")) {
                        break;
                    }
                    if (command.equals("health")) {
                        out.println(health.line());
                    } else if (!command.isEmpty()) {
                        try {
                            execute(command, registry, out);
                        } catch (IllegalStateException failure) {
                            out.println("error storage unavailable");
                        }
                    }
                }
                if (out.checkError()) {
                    return 1;
                }
            }
            return 0;
        } catch (IOException failure) {
            out.println("error input unavailable");
            return 1;
        }
    }

    private static void execute(String line, DeviceRegistry registry, PrintStream out) {
        if (line.equals("help")) {
            out.println(HELP);
            return;
        }
        if (line.equals("list")) {
            var devices = registry.devices();
            out.println("devices=" + devices.size());
            for (var device : devices) {
                var cpu = registry.cpu(device.deviceId());
                out.printf("deviceId=%s state=%s platform=%s capabilities=%s firstSeenAt=%s"
                                + " lastHeartbeatAt=%s heartbeatStatus=%s cpuPercent=%s lastMetricAt=%s metricStatus=%s droppedSamples=%d"
                                + " %s memoryStatus=%s lastMemoryAt=%s %s alias=%s%n",
                        device.deviceId(), device.state(), device.platform(), String.join(",", device.capabilities()),
                        device.firstSeenAt(), device.lastHeartbeatAt() == null ? "-" : device.lastHeartbeatAt(),
                        device.state() == DeviceAccess.State.ACTIVE ? device.heartbeatStatus() : "-",
                        cpu.percent() == null ? "-" : cpu.percent(), cpu.receivedAt() == null ? "-" : cpu.receivedAt(),
                        cpu.status(), cpu.dropped(), memoryFields(cpu.memory()),
                        device.capabilities().contains("memory") ? cpu.memoryStatus() : "NOT_ENABLED",
                        field(cpu.lastMemoryAt()), hostList(cpu.host(), device.capabilities()),
                        validAlias(device.alias()) ? device.alias() : "<hidden>");
            }
            return;
        }
        var parts = line.split(" +", 2);
        if (parts.length == 2) {
            String action = parts[0];
            String argument = parts[1];
            if (action.equals("issue") && validAlias(argument)) {
                var ticket = registry.issue(argument);
                out.printf("issued id=%s code=%s expiresAt=%s%n", ticket.id(), ticket.code(), ticket.expiresAt());
                return;
            }
            var args = argument.split(" +", 2);
            if (action.equals("history") && ID.matcher(args[0]).matches()
                    && (args.length == 1 || args[1].matches("[0-9]{1,4}"))) {
                int minutes = args.length == 1 ? 15 : Integer.parseInt(args[1]);
                if (minutes >= 1 && minutes <= 1440) {
                    history(registry, args[0], minutes, out);
                    return;
                }
            }
            if (action.equals("rename") && args.length == 2 && ID.matcher(args[0]).matches() && validAlias(args[1])) {
                result(out, action, registry.rename(args[0], args[1]));
                return;
            }
            if (ID.matcher(argument).matches()) {
                switch (action) {
                    case "cancel" -> result(out, action, registry.cancel(argument));
                    case "pause" -> result(out, action, registry.pause(argument));
                    case "resume" -> result(out, action, registry.resume(argument));
                    case "revoke" -> result(out, action, registry.revoke(argument));
                    default -> out.println("error invalid command");
                }
                return;
            }
        }
        out.println("error invalid command");
    }

    private static void history(DeviceRegistry registry, String id, int minutes, PrintStream out) {
        var points = registry.history(id, minutes);
        out.println("samples=" + points.size());
        CpuSample prior = null;
        for (var point : points) {
            boolean skew = Duration.between(point.sampledAt(), point.receivedAt()).abs()
                    .compareTo(Duration.ofSeconds(10)) > 0;
            boolean boundary = prior != null && (!prior.sessionId().equals(point.sessionId()) || prior.epoch() != point.epoch()
                    || point.receivedAt().isAfter(prior.receivedAt().plusSeconds(10)));
            boolean gap = boundary || point.missing() != null || prior != null && prior.missing() != null;
            boolean memoryGap = boundary || point.memory().availableBytes() == null
                    || prior != null && prior.memory().availableBytes() == null;
            out.printf("sessionId=%s sequence=%d sampledAt=%s receivedAt=%s %s cpuPercent=%s missing=%s skew=%s gap=%s"
                            + " %s memoryGap=%s%n",
                    ID.matcher(point.sessionId()).matches() ? point.sessionId() : "-", point.sequence(), point.sampledAt(), point.receivedAt(),
                    hostHistory(point.host(), prior == null ? null : prior.host(), boundary),
                    point.cpuPercent() == null ? "-" : point.cpuPercent(),
                    point.missing() == null ? "-" : point.missing(), skew, gap, memoryFields(point.memory()), memoryGap);
            prior = point;
        }
    }

    private static String hostFields(HostMetrics host) {
        var disk = host.disk();
        var net = host.network();
        var tcp = host.tcp();
        return "diskTotalBytes=" + field(disk == null ? null : disk.totalBytes())
                + " diskAvailableBytes=" + field(disk == null ? null : disk.availableBytes())
                + " diskMissing=" + field(disk == null ? null : disk.missing())
                + " networkRxBytesPerSec=" + field(net == null ? null : net.rx().bytesPerSec())
                + " networkRxMissing=" + field(net == null ? null : net.rx().missing())
                + " networkTxBytesPerSec=" + field(net == null ? null : net.tx().bytesPerSec())
                + " networkTxMissing=" + field(net == null ? null : net.tx().missing())
                + " tcpEstablished=" + field(tcp == null ? null : tcp.established())
                + " tcpMissing=" + field(tcp == null ? null : tcp.missing());
    }

    private static String hostList(DeviceRegistry.HostView view, java.util.List<String> caps) {
        return hostFields(view.latest())
                + freshness("disk", view.disk(), caps.contains("disk"))
                + freshness("networkRx", view.rx(), caps.contains("network"))
                + freshness("networkTx", view.tx(), caps.contains("network"))
                + freshness("tcp", view.tcp(), caps.contains("tcp"));
    }

    private static String freshness(String key, DeviceRegistry.Freshness value, boolean enabled) {
        String suffix = Character.toUpperCase(key.charAt(0)) + key.substring(1);
        return " " + key + "Status=" + (enabled ? value.status() : "NOT_ENABLED")
                + " last" + suffix + "At=" + (enabled ? field(value.at()) : "-");
    }

    private static String hostHistory(HostMetrics host, HostMetrics prior, boolean boundary) {
        return hostFields(host)
                + " diskGap=" + (boundary || noDisk(host) || prior != null && noDisk(prior))
                + " networkRxGap=" + (boundary || noRate(host, true) || prior != null && noRate(prior, true))
                + " networkTxGap=" + (boundary || noRate(host, false) || prior != null && noRate(prior, false))
                + " tcpGap=" + (boundary || noTcp(host) || prior != null && noTcp(prior));
    }

    private static boolean noDisk(HostMetrics host) {
        return host.disk() == null || host.disk().totalBytes() == null;
    }

    private static boolean noRate(HostMetrics host, boolean rx) {
        var net = host.network();
        return net == null || (rx ? net.rx() : net.tx()).bytesPerSec() == null;
    }

    private static boolean noTcp(HostMetrics host) {
        return host.tcp() == null || host.tcp().established() == null;
    }

    private static String memoryFields(Memory memory) {
        return "memoryTotalBytes=" + field(memory.totalBytes()) + " memoryAvailableBytes=" + field(memory.availableBytes())
                + " memoryUsedPercent=" + field(memory.usedPercent()) + " memoryMissing=" + field(memory.missing());
    }

    private static Object field(Object value) {
        return value == null ? "-" : value;
    }

    private static boolean validAlias(String alias) {
        return ALIAS.matcher(alias).matches() && !TOKEN.matcher(alias).find();
    }

    private static void result(PrintStream out, String action, boolean changed) {
        out.println((changed ? "ok " : "unchanged ") + action);
    }
}
