package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.DiskSampler;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Set;
import java.util.function.Supplier;

/** 只选择明确的本地块设备挂载点，不沿路径向上寻找可用卷。 */
public final class LinuxDisk implements DiskSampler.Source {
    private static final Set<String> LOCAL = Set.of("ext2", "ext3", "ext4", "xfs", "btrfs",
            "f2fs", "vfat", "exfat", "ntfs3");

    record Mount(long id, long device, String root, String type, String source) {}
    record Node(long mountId, long device, long inode, boolean directory) {}

    record Identity(Mount mount, long inode) {
        String key() {
            // mountinfo 的路径字段已转义；只在核心的选卷比较边界编码。
            return mount.id() + " " + mount.device() + " " + mount.root() + " " + mount.type()
                    + " " + mount.source() + " " + inode;
        }

        boolean matches(Node node) {
            return node.directory() && mount.id() == node.mountId()
                    && mount.device() == node.device() && inode == node.inode();
        }
    }

    interface Access {
        Identity current() throws IOException;
        Node descriptor(int fd) throws IOException;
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
        return new DiskSampler(new LinuxDisk(mountPoint.toString(), new Proc(mountPoint), LinuxVolume::systemLibrary));
    }

    @Override
    public String identity() throws IOException {
        loader.get();
        var current = access.current();
        return current == null ? null : current.key();
    }

    @Override
    public DiskSampler.Value capacity(String identity) throws IOException {
        var selected = access.current();
        if (selected == null || !selected.key().equals(identity)) {
            throw new IOException();
        }
        try (var volume = LinuxVolume.open(loader.get(), path)) {
            verify(selected, volume.fd());
            var value = volume.read();
            verify(selected, volume.fd());
            return value;
        }
    }

    private void verify(Identity selected, int fd) throws IOException {
        if (!selected.matches(access.descriptor(fd)) || !selected.equals(access.current())) {
            throw new IOException();
        }
    }

    private record Proc(Path root) implements Access {
        @Override
        public Identity current() throws IOException {
            if (!root.isAbsolute() || !root.equals(root.normalize()) || !root.equals(Path.of(root.toString()))) {
                return null;
            }
            Mount mount;
            try (var reader = Files.newBufferedReader(Path.of("/proc/self/mountinfo"))) {
                mount = mount(reader, root.toString());
            }
            if (mount == null || !root.equals(root.toRealPath())) {
                return null;
            }
            var node = attributes(root, mount.id(), LinkOption.NOFOLLOW_LINKS);
            if (!node.directory() || mount.device() != node.device() || node.inode() == 0) {
                return null;
            }
            return new Identity(mount, node.inode());
        }

        @Override
        public Node descriptor(int fd) throws IOException {
            try (var reader = Files.newBufferedReader(Path.of("/proc/self/fdinfo/" + fd))) {
                // 必须跟随 procfs 的描述符链接，而不是读取链接自身。
                return attributes(Path.of("/proc/self/fd/" + fd), mountId(reader));
            }
        }

        private static Node attributes(Path path, long id, LinkOption... options) throws IOException {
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
        String escaped = target.replace("\\", "\\134").replace(" ", "\\040")
                .replace("\t", "\\011").replace("\n", "\\012");
        Mount found = null;
        for (String line; (line = reader.readLine()) != null;) {
            String[] columns = line.split(" ", 6);
            if (columns.length != 6) {
                return null;
            }
            if (!escaped.equals(columns[4])) {
                continue;
            }
            int separator = columns[5].indexOf(" - ");
            if (found != null || separator < 0 || !columns[0].matches("[1-9][0-9]*")
                    || !columns[2].matches("[0-9]+:[0-9]+") || !columns[3].startsWith("/")) {
                return null;
            }
            String[] fs = columns[5].substring(separator + 3).split(" ", 3);
            if (fs.length != 3 || !LOCAL.contains(fs[0]) || !fs[1].startsWith("/dev/")) {
                return null;
            }
            try {
                String[] parts = columns[2].split(":");
                long major = Integer.parseUnsignedInt(parts[0]);
                long minor = Integer.parseUnsignedInt(parts[1]);
                long device = ((major & 0xfff) << 8) | ((major & 0xfffff000L) << 32)
                        | (minor & 0xff) | ((minor & 0xffffff00L) << 12);
                found = new Mount(Long.parseLong(columns[0]), device, columns[3], fs[0], fs[1]);
            } catch (NumberFormatException invalid) {
                return null;
            }
        }
        return found;
    }
}
