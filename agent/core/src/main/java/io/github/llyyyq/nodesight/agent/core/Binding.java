package io.github.llyyyq.nodesight.agent.core;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;

public record Binding(String center, String certificate, String deviceId, String credential, List<String> capabilities) {
    static final List<String> CPU = List.of("cpu");
    static final List<String> CPU_MEMORY = List.of("cpu", "memory");

    Binding(String center, String certificate, String deviceId, String credential) {
        this(center, certificate, deviceId, credential, CPU);
    }

    static URI target(String url) throws IOException {
        require(url.matches("https://127[.]0[.]0[.]1:[1-9][0-9]{0,4}"));
        URI uri = URI.create(url);
        require(uri.getPort() <= 65535);
        return uri;
    }

    public Binding {
        capabilities = List.copyOf(capabilities);
        if (!capabilities.contains("cpu") || capabilities.size() != Set.copyOf(capabilities).size()
                || !Set.of("cpu", "memory", "disk", "network", "tcp").containsAll(capabilities)) {
            throw new IllegalArgumentException("Invalid capabilities");
        }
        if (deviceId == null || !deviceId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                || credential == null || !credential.matches("[a-zA-Z0-9._~+/-]+=*")) {
            throw new IllegalArgumentException();
        }
    }

    @Override
    public String toString() {
        return "Binding[redacted]";
    }

    static Path destination(Path dir) {
        return dir.resolve("binding.json");
    }

    static Binding load(Path dir) throws IOException {
        // 当前 run 只实现 CPU 和内存，不能以授权子集连接中心。
        var binding = BindingStore.CURRENT.load(dir).binding();
        require(CPU_MEMORY.containsAll(binding.capabilities()));
        return binding;
    }

    void save(Path dir) throws IOException {
        BindingStore.CURRENT.save(dir, this, null, null);
    }

    private static final int MAX_BYTES = 64 * 1024;

    static byte[] read(Path dir) throws IOException {
        Path file = destination(dir);
        permissions(file, false);
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            require(bytes.length <= MAX_BYTES);
            return bytes;
        }
    }

    static void publish(Path dir, byte[] bytes) throws IOException {
        require(bytes.length <= MAX_BYTES);
        Files.createDirectories(dir);
        Path temp = Files.createTempFile(dir, ".binding-", ".tmp");
        try {
            permissions(temp, true);
            Files.write(temp, bytes, LinkOption.NOFOLLOW_LINKS,
                    java.nio.file.StandardOpenOption.WRITE);
            permissions(temp, false);
            // 发布完整文件，目标已存在时原子失败，避免 ATOMIC_MOVE 覆盖已有绑定。
            Files.createLink(destination(dir), temp);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void permissions(Path file, boolean create) throws IOException {
        require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS));
        var owner = Files.getOwner(file, LinkOption.NOFOLLOW_LINKS);
        var lookup = file.getFileSystem().getUserPrincipalLookupService();
        require(owner.equals(lookup.lookupPrincipalByName(System.getProperty("user.name"))));
        var view = Files.getFileAttributeView(file, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) {
            var mode = PosixFilePermissions.fromString("rw-------");
            if (create) {
                Files.setPosixFilePermissions(file, mode);
            }
            require(Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS).equals(mode));
        } else {
            if (create) {
                view.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
            }
            var entries = view.getAcl();
            require(entries.size() == 1 && entries.getFirst().principal().equals(owner)
                    && entries.getFirst().type() == AclEntryType.ALLOW);
        }
    }
}
