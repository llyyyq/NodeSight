package io.github.llyyyq.nodesight.center;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import io.github.llyyyq.nodesight.center.device.DeviceAccess;
import io.github.llyyyq.nodesight.center.device.DeviceRegistry;

/** 仅供启动中心的本机进程使用。输入输出流由启动方持有。 */
final class OwnerConsole {
    private static final String HELP = "issue <别名> | cancel <绑定编号> | list | rename <deviceId> <新别名>"
            + " | pause <deviceId> | resume <deviceId> | revoke <deviceId> | help | quit";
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
                    if (!command.isEmpty()) {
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
                out.printf("deviceId=%s state=%s platform=%s capabilities=%s firstSeenAt=%s"
                                + " lastHeartbeatAt=%s heartbeatStatus=%s alias=%s%n",
                        device.deviceId(), device.state(), device.platform(), String.join(",", device.capabilities()),
                        device.firstSeenAt(), device.lastHeartbeatAt() == null ? "-" : device.lastHeartbeatAt(),
                        device.state() == DeviceAccess.State.ACTIVE ? device.heartbeatStatus() : "-",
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

    private static boolean validAlias(String alias) {
        return ALIAS.matcher(alias).matches() && !TOKEN.matcher(alias).find();
    }

    private static void result(PrintStream out, String action, boolean changed) {
        out.println((changed ? "ok " : "unchanged ") + action);
    }
}
