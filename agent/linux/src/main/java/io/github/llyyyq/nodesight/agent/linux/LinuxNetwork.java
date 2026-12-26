package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.NetworkSampler;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static io.github.llyyyq.nodesight.agent.core.NetworkSampler.*;

public final class LinuxNetwork {
    private LinuxNetwork() {}

    interface Card {
        Object key() throws IOException;
        String read(String field) throws IOException;
    }

    private record Local(Object key, int index) implements Identity {
        @Override
        public String toString() { return "Local[private]"; }
    }

    private record DirectoryKey(Path location, Object fileKey) {
        @Override
        public String toString() { return "DirectoryKey[private]"; }
    }

    public record Target(String name, int type, String permanentAddress) implements Identity {
        public Target {
            if (!validName(name) || type != 1 || permanentAddress == null
                    || !permanentAddress.matches("[0-9a-f][02468ace](?::[0-9a-f]{2}){5}")
                    || permanentAddress.equals("00:00:00:00:00:00")) {
                throw new IllegalArgumentException();
            }
        }

        @Override
        public String toString() { return "Target[private]"; }
    }

    private interface Query<T> {
        T apply(Card card) throws IOException;
    }

    private static boolean validName(String name) {
        return name != null && name.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,14}") && !name.equals("lo");
    }

    interface Resolver {
        Target bind(String name) throws IOException;
    }

    public static Map<String, Target> candidates() throws IOException {
        if (!"Linux".equals(System.getProperty("os.name"))) {
            throw new IOException();
        }
        return candidates(Path.of("/sys/class/net"), LinuxNetwork::bind);
    }

    static Map<String, Target> candidates(Path root, Resolver resolver) throws IOException {
        var choices = new HashMap<String, Target>();
        try (var entries = Files.newDirectoryStream(root)) {
            for (var entry : entries) {
                String name = entry.getFileName().toString();
                if (!validName(name)) {
                    continue;
                }
                try {
                    choices.put(name, resolver.bind(name));
                } catch (IOException unavailable) {
                    // 枚举期间消失或无法验证的接口不可选。
                }
            }
            return Map.copyOf(choices);
        } catch (IOException | RuntimeException failure) {
            throw new IOException();
        }
    }

    public static Target bind(String name) throws IOException {
        try {
            return withCard(name, card -> bind(name, card));
        } catch (IOException | RuntimeException failure) {
            throw new IOException();
        }
    }

    static Target bind(String name, Card card) throws IOException {
        try {
            Object key = card.key();
            String index = card.read("ifindex");
            var selected = identify(name, card);
            String flags = card.read("flags");
            if (key == null || !index.matches("[1-9][0-9]{0,9}") || Long.parseLong(index) > Integer.MAX_VALUE
                    || !flags.matches("0x[0-9A-Fa-f]{1,8}") || (Integer.parseUnsignedInt(flags.substring(2), 16) & 8) != 0
                    || !selected.equals(identify(name, card)) || !index.equals(card.read("ifindex"))
                    || !key.equals(card.key())) {
                throw new IOException();
            }
            return selected;
        } catch (IOException | RuntimeException failure) {
            throw new IOException();
        }
    }

    private static Target identify(String name, Card card) throws IOException {
        // NET_ADDR_PERM 表明当前地址由内核标识为永久地址。拒绝随机、继承或手工设置的地址。
        if (!"1".equals(card.read("type")) || !"0".equals(card.read("addr_assign_type"))) {
            throw new IllegalArgumentException();
        }
        String address = card.read("address");
        if (!"0".equals(card.read("addr_assign_type"))) {
            throw new IllegalArgumentException();
        }
        return new Target(name, 1, address);
    }

    public static NetworkSampler reopen(Target target) {
        return NetworkSampler.reopen(target, () -> withCard(target.name(), card -> verified(target, card)));
    }

    static NetworkSampler reopen(Target target, Card card) {
        return NetworkSampler.reopen(target, () -> verified(target, card));
    }

    private static Reading verified(Target target, Card card) throws IOException {
        try {
            if (!target.equals(identify(target.name(), card))) {
                return Reading.unavailable(Missing.TARGET_CHANGED);
            }
            var reading = read(card);
            if (reading.identity() == null) {
                return reading;
            }
            var local = (Local) reading.identity();
            if (!target.equals(identify(target.name(), card)) || !local.key().equals(card.key())
                    || !Integer.toString(local.index()).equals(card.read("ifindex"))) {
                return Reading.unavailable(Missing.TARGET_CHANGED);
            }
            return new Reading(new Instance(target, local), reading.rx(), reading.tx());
        } catch (IllegalArgumentException changed) {
            return Reading.unavailable(Missing.TARGET_CHANGED);
        }
    }

    public static NetworkSampler select(String name) {
        if (!validName(name)) {
            return new NetworkSampler(() -> Reading.unavailable(Missing.INVALID_DATA));
        }
        return new NetworkSampler(() -> withCard(name, LinuxNetwork::read));
    }

    private static <T> T withCard(String name, Query<T> query) throws IOException {
        if (!validName(name) || !"Linux".equals(System.getProperty("os.name"))) {
            throw new UnsupportedOperationException();
        }
        Path link = Path.of("/sys/class/net", name);
        Path real = link.toRealPath();
        if (!real.startsWith("/sys/devices") || !real.endsWith(Path.of("net", name))
                || !"sysfs".equals(Files.getFileStore(real).type())) {
            throw new UnsupportedOperationException();
        }
        try (var stream = Files.newDirectoryStream(real)) {
            if (!(stream instanceof SecureDirectoryStream<Path> directory)) {
                throw new UnsupportedOperationException();
            }
            return query.apply(new Sysfs(link, real, directory));
        }
    }

    private record Sysfs(Path link, Path real, SecureDirectoryStream<Path> directory) implements Card {
        @Override
        public String toString() { return "Sysfs[private]"; }

        @Override
        public Object key() throws IOException {
            var opened = directory.getFileAttributeView(BasicFileAttributeView.class).readAttributes().fileKey();
            if (opened == null || !real.equals(link.toRealPath())
                    || !opened.equals(Files.readAttributes(link, BasicFileAttributes.class).fileKey())) {
                return null;
            }
            return new DirectoryKey(real, opened);
        }

        @Override
        public String read(String field) throws IOException {
            if (field.equals("rx_bytes") || field.equals("tx_bytes")) {
                try (var stats = directory.newDirectoryStream(Path.of("statistics"), LinkOption.NOFOLLOW_LINKS)) {
                    return text(stats, field);
                }
            }
            return text(directory, field);
        }

        private static String text(SecureDirectoryStream<Path> dir, String field) throws IOException {
            try (var input = Channels.newInputStream(dir.newByteChannel(Path.of(field),
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)))) {
                byte[] data = input.readNBytes(64);
                if (data.length == 64) {
                    throw new IOException();
                }
                return new String(data, StandardCharsets.US_ASCII).stripTrailing();
            }
        }
    }

    static Reading read(Card card) throws IOException {
        Object key = card.key();
        if (key == null) {
            return Reading.unavailable(Missing.TARGET_CHANGED);
        }
        String index = card.read("ifindex");
        String flags = card.read("flags");
        if (!index.matches("[1-9][0-9]{0,9}") || !flags.matches("0x[0-9A-Fa-f]{1,8}")) {
            return Reading.unavailable(Missing.INVALID_DATA);
        }
        long number = Long.parseLong(index);
        if (number > Integer.MAX_VALUE) {
            return Reading.unavailable(Missing.INVALID_DATA);
        }
        int bits = Integer.parseUnsignedInt(flags.substring(2), 16);
        if ((bits & 8) != 0) { // IFF_LOOPBACK
            return Reading.unavailable(Missing.UNSUPPORTED);
        }
        var target = new Local(key, (int) number);
        String state = card.read("operstate");
        if ((bits & 1) == 0 || !(state.equals("up") || state.equals("unknown"))) {
            return new Reading(target, Missing.DOWN, Missing.DOWN);
        }
        Counter rx = counter(card, "rx_bytes");
        Counter tx = counter(card, "tx_bytes");
        if (!index.equals(card.read("ifindex")) || !key.equals(card.key())) {
            return Reading.unavailable(Missing.TARGET_CHANGED);
        }
        if (!state.equals(card.read("operstate")) || !flags.equals(card.read("flags"))) {
            return new Reading(target, Missing.DOWN, Missing.DOWN);
        }
        return new Reading(target, rx, tx);
    }

    private static Counter counter(Card card, String field) {
        try {
            String text = card.read(field);
            if (!text.matches("[0-9]{1,20}")) {
                return Missing.INVALID_DATA;
            }
            return new Octets(Long.parseUnsignedLong(text));
        } catch (NumberFormatException malformed) {
            return Missing.INVALID_DATA;
        } catch (AccessDeniedException | SecurityException denied) {
            return Missing.DENIED;
        } catch (IOException failed) {
            return Missing.READ_FAILED;
        }
    }
}
