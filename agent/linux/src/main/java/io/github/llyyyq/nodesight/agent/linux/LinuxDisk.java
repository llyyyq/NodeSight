package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.DiskSampler;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** 只选择明确的本地块设备挂载点，不沿路径向上寻找可用卷。 */
public final class LinuxDisk implements DiskSampler.Source {
    private static final Set<String> LOCAL = Set.of("ext2", "ext3", "ext4", "xfs", "btrfs",
            "f2fs", "vfat", "exfat", "ntfs3");

    record Mount(long id, long device, String root, String type, String source) {
        String key() {
            return id + " " + device + " " + root + " " + type + " " + source;
        }

        String decodedRoot() {
            return root.replace("\\040", " ").replace("\\011", "\t")
                    .replace("\\012", "\n").replace("\\134", "\\");
        }

        boolean matches(Target saved) {
            return type.equals(saved.fileSystem()) && decodedRoot().equals(saved.mountRoot());
        }

        boolean matchesKey(String expected) {
            // 末段为 inode；此前的完整挂载记录可在访问路径之前核对。
            int end = expected.lastIndexOf(' ');
            return end > 0 && key().equals(expected.substring(0, end));
        }
    }

    record Node(long mountId, long device, long inode, boolean directory) {}

    record Identity(Mount mount, long inode) {
        String key() {
            // mountinfo 的路径字段已转义；只在核心的选卷比较边界编码。
            return mount.key() + " " + inode;
        }

        boolean matches(Node node) {
            return node.directory() && mount.id() == node.mountId()
                    && mount.device() == node.device() && inode == node.inode();
        }
    }

    interface Access {
        Identity current(String expected, Target saved) throws IOException;
        Node descriptor(int fd, long expectedId) throws IOException;
    }

    private final String path;
    private final Access access;
    private final Supplier<LinuxVolume.LibC> loader;

    LinuxDisk(String path, Access access, Supplier<LinuxVolume.LibC> loader) {
        this.path = path;
        this.access = access;
        this.loader = loader;
    }

    public static DiskSampler system() {
        return select(Path.of("/"));
    }

    public static DiskSampler select(Path mountPoint) {
        return new DiskSampler(local(mountPoint, false));
    }

    private static LinuxDisk local(Path mountPoint, boolean reopening) {
        return new LinuxDisk(mountPoint.toString(), new Proc(mountPoint, reopening), LinuxVolume::systemLibrary);
    }

    @Override
    public String identity() throws IOException {
        return identity(null);
    }

    @Override
    public String identity(String expected) throws IOException {
        return identity(expected, null);
    }

    private String identity(String expected, Target saved) throws IOException {
        loader.get();
        var current = access.current(expected, saved);
        if (current != null && saved != null
                && (!current.mount().matches(saved) || current.inode() != saved.inode())) {
            throw new DiskSampler.TargetChangedException();
        }
        return current == null ? null : current.key();
    }

    public record Target(String mountPoint, String mountRoot, String fileSystem, long inode, UUID fileSystemUuid) {
        public Target {
            if (!absolute(mountPoint) || !absolute(mountRoot) || !"ext4".equals(fileSystem) || inode <= 0
                    || fileSystemUuid == null || fileSystemUuid.equals(new UUID(0, 0))) {
                throw new IllegalArgumentException();
            }
        }

        private static boolean absolute(String path) {
            if (path == null || !path.startsWith("/") || path.indexOf('\0') >= 0) {
                return false;
            }
            if (!path.equals("/")) {
                for (String part : path.substring(1).split("/", -1)) {
                    if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                        return false;
                    }
                }
            }
            return true;
        }

        @Override
        public String toString() { return "Target[local]"; }
    }

    interface Mapping {
        boolean matches(Mount mount, UUID id) throws IOException;
    }

    public static Target bindSystem() throws IOException {
        return bind(Path.of("/"));
    }

    public static Target bind(Path mountPoint) throws IOException {
        return local(mountPoint, false).bindTarget(LinuxDisk::mapped);
    }

    Target bindTarget(Mapping mapping) throws IOException {
        try {
            loader.get();
            var selected = access.current(null, null);
            if (selected == null) {
                throw new IOException();
            }
            return snapshot(selected.key(), mapping, null).target();
        } catch (AccessDeniedException | SecurityException denied) {
            throw new AccessDeniedException("");
        } catch (IOException | RuntimeException | LinkageError failure) {
            throw new IOException();
        }
    }

    public static DiskSampler reopen(Target target) {
        return local(Path.of(target.mountPoint()), true).openTarget(target, LinuxDisk::mapped);
    }

    DiskSampler openTarget(Target target, Mapping mapping) {
        return DiskSampler.reopen(new DiskSampler.Source() {
            public String identity() throws IOException {
                return identity(null);
            }

            @Override
            public String identity(String expected) throws IOException {
                return LinuxDisk.this.identity(expected, target);
            }

            public DiskSampler.Value capacity(String identity) throws IOException {
                return snapshot(identity, mapping, target).value();
            }
        });
    }

    private record Snapshot(Target target, DiskSampler.Value value) {}

    @Override
    public DiskSampler.Value capacity(String identity) throws IOException {
        return snapshot(identity, null, null).value();
    }

    private Snapshot snapshot(String identity, Mapping mapping, Target expected) throws IOException {
        var selected = access.current(identity, expected);
        if (selected == null) {
            throw new DiskSampler.IdentityUnavailableException();
        }
        if (!selected.key().equals(identity)) {
            throw new DiskSampler.TargetChangedException();
        }
        try (var volume = LinuxVolume.open(loader.get(), path)) {
            verify(selected, volume.fd());
            Target target = mapping == null ? null : resolve(selected, volume, mapping, expected);
            if (expected != null && !expected.equals(target)) {
                throw new DiskSampler.TargetChangedException();
            }
            var value = volume.read();
            if (mapping != null) {
                // 先保留已观察到的换卷证据，映射查询期间仍可能发生换挂。
                UUID uuid = checkedUuid(volume, target);
                verify(selected, volume.fd());
                if (!mapping.matches(selected.mount(), uuid)) {
                    throw new IOException();
                }
            }
            verify(selected, volume.fd());
            return new Snapshot(target, value);
        }
    }

    private Target resolve(Identity identity, LinuxVolume volume, Mapping mapping, Target expected)
            throws IOException {
        Mount mount = identity.mount();
        UUID uuid = checkedUuid(volume, expected);
        if (!"ext4".equals(mount.type()) || !mapping.matches(mount, uuid)) {
            throw new IOException();
        }
        return new Target(path, mount.decodedRoot(), mount.type(), identity.inode(), uuid);
    }

    private static UUID checkedUuid(LinuxVolume volume, Target expected) throws IOException {
        UUID uuid = volume.fileSystemUuid();
        // 短 fd 已给出有效身份，不能让后续映射暂失掩盖换卷证据。
        if (expected != null && !expected.fileSystemUuid().equals(uuid)) {
            throw new DiskSampler.TargetChangedException();
        }
        return uuid;
    }

    private static boolean mapped(Mount mount, UUID uuid) throws IOException {
        if (!mount.source().matches("/dev/(?:mapper/)?[A-Za-z0-9_+.-]+")) {
            return false;
        }
        long source = blockDevice(Path.of(mount.source()));
        long alias = blockDevice(Path.of("/dev/disk/by-uuid", uuid.toString()));
        // by-uuid 链接只有一个赢家，必须再核对 udev 为该链接保留的全部声明。
        var claims = new ArrayList<String>();
        Path directory = Path.of("/run/udev/links", "disk\\x2fby-uuid\\x2f" + uuid);
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                if (!claims.isEmpty()) {
                    return false;
                }
                claims.add(entry.getFileName().toString());
            }
        } catch (java.nio.file.DirectoryIteratorException failed) {
            throw failed.getCause();
        }
        return unique(mount.device(), source, alias, claims);
    }

    private static long blockDevice(Path path) throws IOException {
        var attrs = Files.readAttributes(path, "unix:mode,rdev");
        if (((int) attrs.get("mode") & 0170000) != 0060000) {
            throw new IOException();
        }
        return (long) attrs.get("rdev");
    }

    static boolean unique(long device, long source, long alias, List<String> claims) {
        long major = ((device >>> 8) & 0xfff) | ((device >>> 32) & 0xfffff000L);
        long minor = (device & 0xff) | ((device >>> 12) & 0xffffff00L);
        return device != 0 && device == source && device == alias && claims.size() == 1
                && claims.getFirst().equals("b" + major + ":" + minor);
    }

    private void verify(Identity selected, int fd) throws IOException {
        var node = access.descriptor(fd, selected.mount().id());
        if (node == null) {
            throw new DiskSampler.IdentityUnavailableException();
        }
        if (!selected.matches(node)) {
            throw new DiskSampler.TargetChangedException();
        }
        var current = access.current(selected.key(), null);
        if (current == null) {
            throw new DiskSampler.IdentityUnavailableException();
        }
        if (!selected.equals(current)) {
            throw new DiskSampler.TargetChangedException();
        }
    }

    static class Proc implements Access {
        private final Path root;
        private final boolean reopening;

        Proc(Path root, boolean reopening) {
            this.root = root;
            this.reopening = reopening;
        }

        BufferedReader reader(String file) throws IOException {
            return Files.newBufferedReader(Path.of(file));
        }

        Path realPath() throws IOException {
            return root.toRealPath();
        }

        @Override
        public Identity current(String expected, Target saved) throws IOException {
            if (!root.isAbsolute() || !root.equals(root.normalize()) || !root.equals(Path.of(root.toString()))) {
                return null;
            }
            Mount mount;
            try (var reader = reader("/proc/self/mountinfo")) {
                mount = reopening ? observeMount(reader, root.toString(), expected, saved)
                        : mount(reader, root.toString());
                if (mount == null) {
                    return null;
                }
            }
            if (!root.equals(realPath())) {
                return null;
            }
            var node = attributes(root, mount.id(), LinkOption.NOFOLLOW_LINKS);
            if (!node.directory() || mount.device() != node.device() || node.inode() == 0) {
                return null;
            }
            return new Identity(mount, node.inode());
        }

        @Override
        public Node descriptor(int fd, long expectedId) throws IOException {
            try (var reader = reader("/proc/self/fdinfo/" + fd)) {
                long id = mountId(reader);
                if (id != expectedId) {
                    throw new DiskSampler.TargetChangedException();
                }
                // 必须跟随 procfs 的描述符链接，而不是读取链接自身。
                return attributes(Path.of("/proc/self/fd/" + fd), id);
            }
        }

        Node attributes(Path path, long id, LinkOption... options) throws IOException {
            var attrs = Files.readAttributes(path, "unix:dev,ino,isDirectory", options);
            return new Node(id, (long) attrs.get("dev"), (long) attrs.get("ino"),
                    Boolean.TRUE.equals(attrs.get("isDirectory")));
        }
    }

    static long mountId(BufferedReader reader) throws IOException {
        long id = 0;
        for (String line; (line = reader.readLine()) != null;) {
            if (line.startsWith("mnt_id:")) {
                String value = line.substring(7).strip();
                if (id != 0 || !value.matches("[1-9][0-9]*")) {
                    throw new IOException();
                }
                try {
                    id = Long.parseLong(value);
                } catch (NumberFormatException invalid) {
                    throw new IOException();
                }
            }
        }
        if (id == 0) {
            throw new IOException();
        }
        return id;
    }

    static Mount mount(BufferedReader reader, String target) throws IOException {
        var mount = parseTable(reader, target, null, null);
        return mount != null && supported(mount) ? mount : null;
    }

    static Mount observeMount(BufferedReader reader, String target, String expected, Target saved) throws IOException {
        var mount = parseTable(reader, target, expected, saved);
        if (mount != null && !supported(mount)) {
            throw new DiskSampler.TargetChangedException();
        }
        return mount;
    }

    private static boolean supported(Mount mount) {
        return LOCAL.contains(mount.type()) && mount.source().startsWith("/dev/");
    }

    private static Mount parseTable(BufferedReader reader, String target, String expected, Target saved)
            throws IOException {
        String escaped = target.replace("\\", "\\134").replace(" ", "\\040")
                .replace("\t", "\\011").replace("\n", "\\012");
        Mount found = null;
        boolean uncertain = false;
        for (String line; (line = reader.readLine()) != null;) {
            String[] columns = line.split(" ", 6);
            if (columns.length != 6) {
                uncertain = true;
                continue;
            }
            if (!escaped.equals(columns[4])) {
                continue;
            }
            Mount record = parseMount(columns);
            if (record == null) {
                uncertain = true;
                continue;
            }
            // 逐条处理确证的矛盾；重复或残缺记录只使本轮不可用，不能遮蔽其他证据。
            if (expected != null && !record.matchesKey(expected)
                    || found != null && found.id() != record.id()
                    || saved != null && !record.matches(saved)) {
                throw new DiskSampler.TargetChangedException();
            }
            uncertain |= found != null;
            found = record;
        }
        return uncertain ? null : found;
    }


    private static Mount parseMount(String[] columns) {
        int separator = columns[5].indexOf(" - ");
        if (separator <= 0 || !columns[0].matches("[1-9][0-9]*") || !columns[1].matches("[0-9]+")
                || !columns[2].matches("[0-9]+:[0-9]+") || !columns[3].startsWith("/")) {
            return null;
        }
        String[] fs = columns[5].substring(separator + 3).split(" ", -1);
        if (fs.length != 3 || fs[0].isEmpty() || fs[2].isEmpty()) {
            return null;
        }
        try {
            Long.parseLong(columns[1]);
            String[] parts = columns[2].split(":");
            long major = Integer.parseUnsignedInt(parts[0]);
            long minor = Integer.parseUnsignedInt(parts[1]);
            long device = ((major & 0xfff) << 8) | ((major & 0xfffff000L) << 32)
                    | (minor & 0xff) | ((minor & 0xffffff00L) << 12);
            return new Mount(Long.parseLong(columns[0]), device, columns[3], fs[0], fs[1]);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
