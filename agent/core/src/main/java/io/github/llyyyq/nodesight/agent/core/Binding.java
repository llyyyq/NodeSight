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
import java.util.UUID;

import static io.github.llyyyq.nodesight.agent.core.Protocol.*;

record Binding(String center, String certificate, String deviceId, String credential) {
    static URI target(String url) throws IOException {
        require(url.matches("https://127[.]0[.]0[.]1:[1-9][0-9]{0,4}"));
        URI uri = URI.create(url);
        require(uri.getPort() <= 65535);
        return uri;
    }

    Binding {
        if (!UUID.fromString(deviceId).toString().equals(deviceId)
                || !credential.matches("[a-zA-Z0-9._~+/-]+=*")) {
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
        Path file = destination(dir);
        permissions(file, false);
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(65537);
            require(bytes.length <= 65536);
            return JSON.readValue(bytes, Binding.class);
        }
    }

    void save(Path dir) throws IOException {
        Files.createDirectories(dir);
        Path temp = Files.createTempFile(dir, ".binding-", ".tmp");
        try {
            permissions(temp, true);
            Files.write(temp, JSON.writeValueAsBytes(this), LinkOption.NOFOLLOW_LINKS,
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
