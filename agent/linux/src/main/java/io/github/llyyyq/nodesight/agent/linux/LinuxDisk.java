package io.github.llyyyq.nodesight.agent.linux;

import io.github.llyyyq.nodesight.agent.core.DiskSampler;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Set;

/** 只选择明确的本地块设备挂载点，不沿路径向上寻找可用卷。 */
public final class LinuxDisk implements DiskSampler.Source {
    private static final Set<String> LOCAL = Set.of("ext2", "ext3", "ext4", "xfs", "btrfs",
            "f2fs", "vfat", "exfat", "ntfs3");
    private final Path root;

    private LinuxDisk(Path root) {
        this.root = root;
    }

    public static DiskSampler system() {
        return select(Path.of("/"));
    }

    public static DiskSampler select(Path mountPoint) {
        return new DiskSampler(new LinuxDisk(mountPoint));
    }

    @Override
    public String identity() throws IOException {
        if (!root.isAbsolute() || !root.equals(root.normalize())) {
            return null;
        }
        String id;
        try (var reader = Files.newBufferedReader(Path.of("/proc/self/mountinfo"))) {
            id = mount(reader, root.toString());
        }
        if (id == null || !root.equals(root.toRealPath())) {
            return null;
        }
        var attributes = Files.readAttributes(root, "unix:dev,ino,isDirectory", LinkOption.NOFOLLOW_LINKS);
        if (!Boolean.TRUE.equals(attributes.get("isDirectory"))) {
            return null;
        }
        // mount ID 卸载后可以复用，另核对实际设备号和挂载根 inode。
        long dev = (long) attributes.get("dev");
        long major = ((dev >>> 8) & 0xfff) | ((dev >>> 32) & 0xfffff000L);
        long minor = (dev & 0xff) | ((dev >>> 12) & 0xffffff00L);
        return id.startsWith(major + ":" + minor + " ") ? id + " " + attributes.get("ino") : null;
    }

    static String mount(BufferedReader reader, String target) throws IOException {
        String escaped = target.replace("\\", "\\134").replace(" ", "\\040")
                .replace("\t", "\\011").replace("\n", "\\012");
        String found = null;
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
            found = columns[2] + " " + columns[0] + " " + columns[3] + " " + fs[0] + " " + fs[1];
        }
        return found;
    }

    @Override
    public DiskSampler.Value capacity(String identity) throws IOException {
        var store = Files.getFileStore(root);
        if (!LOCAL.contains(store.type()) || !identity.contains(" " + store.type() + " ")) {
            throw new IOException();
        }
        long total = store.getTotalSpace();
        if (!identity.equals(identity())) {
            throw new IOException();
        }
        return new DiskSampler.Value(total, store.getUsableSpace());
    }
}
