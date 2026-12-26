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
import java.util.Set;

import static io.github.llyyyq.nodesight.agent.core.NetworkSampler.*;

public final class LinuxNetwork {
    private LinuxNetwork() {}

    interface Card {
        Object key() throws IOException;
        String read(String field) throws IOException;
    }

    private record Target(Object key, int index) implements Identity {}
    private record DirectoryKey(Path location, Object fileKey) {}

    public static NetworkSampler select(String name) {
        if (name == null || !name.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,14}") || name.equals("lo")) {
            return new NetworkSampler(() -> Reading.unavailable(Missing.INVALID_DATA));
        }
        return new NetworkSampler(() -> {
            if (!"Linux".equals(System.getProperty("os.name"))) {
                return Reading.unavailable(Missing.UNSUPPORTED);
            }
            Path link = Path.of("/sys/class/net", name);
            Path real = link.toRealPath();
            if (!real.startsWith("/sys/devices") || !real.endsWith(Path.of("net", name))
                    || !"sysfs".equals(Files.getFileStore(real).type())) {
                return Reading.unavailable(Missing.UNSUPPORTED);
            }
            try (var stream = Files.newDirectoryStream(real)) {
                if (!(stream instanceof SecureDirectoryStream<Path> directory)) {
                    return Reading.unavailable(Missing.UNSUPPORTED);
                }
                return read(new Sysfs(link, real, directory));
            }
        });
    }

    private record Sysfs(Path link, Path real, SecureDirectoryStream<Path> directory) implements Card {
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
        var target = new Target(key, (int) number);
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
