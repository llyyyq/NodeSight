package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import io.github.llyyyq.nodesight.agent.core.DiskSampler;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.util.Locale;
import java.util.UUID;

public final class WindowsDisk implements DiskSampler.Source {
    interface Kernel extends StdCallLibrary {
        Kernel INSTANCE = Native.load("kernel32", Kernel.class);

        int GetWindowsDirectoryW(char[] path, int size);
        int GetDriveTypeW(WString root);
        boolean GetVolumeNameForVolumeMountPointW(WString root, char[] name, int size);
        boolean GetVolumeInformationW(WString root, char[] label, int labelLength, int[] serial,
                                      int[] maxName, int[] flags, char[] type, int typeLength);
        int GetDiskSpaceInformationW(WString root, Memory info);
    }

    public record Target(String driveRoot, UUID volumeGuid, long serialNumber, String fileSystem) {
        public Target {
            if (driveRoot == null || !driveRoot.matches("[A-Za-z]:\\\\") || volumeGuid == null
                    || volumeGuid.equals(new UUID(0, 0)) || serialNumber <= 0 || serialNumber > 0xffffffffL
                    || fileSystem == null || !fileSystem.matches("[A-Za-z0-9._-]{1,32}")) {
                throw new IllegalArgumentException();
            }
            driveRoot = driveRoot.toUpperCase(Locale.ROOT);
            fileSystem = fileSystem.toUpperCase(Locale.ROOT);
        }

        @Override
        public String toString() { return "Target[local]"; }
    }

    interface Probe {
        Target current(String root) throws IOException;
        default Target current(String root, Target expected) throws IOException {
            return current(root);
        }
        DiskSampler.Value capacity(UUID guid) throws IOException;
    }

    private final String drive;
    private final Probe probe;
    private final Target expected;

    private WindowsDisk(String drive, Probe probe, Target expected) {
        this.drive = drive;
        this.probe = probe;
        this.expected = expected;
    }

    public static DiskSampler system() {
        return new DiskSampler(new WindowsDisk(null, LOCAL, null));
    }

    public static DiskSampler select(String driveRoot) {
        return new DiskSampler(new WindowsDisk(java.util.Objects.requireNonNull(driveRoot), LOCAL, null));
    }

    public static Target bindSystem() throws IOException {
        return bind(null, LOCAL);
    }

    public static Target bind(String driveRoot) throws IOException {
        if (driveRoot == null) {
            throw new IOException();
        }
        return bind(driveRoot, LOCAL);
    }

    static Target bind(String root, Probe probe) throws IOException {
        try {
            var target = probe.current(root);
            if (target == null || !target.equals(probe.current(root))) {
                throw new IOException();
            }
            return target;
        } catch (AccessDeniedException | SecurityException denied) {
            throw new AccessDeniedException("");
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            throw new IOException();
        }
    }

    public static DiskSampler reopen(Target target) {
        return reopen(target, LOCAL);
    }

    static DiskSampler reopen(Target target, Probe probe) {
        return DiskSampler.reopen(new WindowsDisk(target.driveRoot(), probe, target));
    }

    @Override
    public String identity() throws IOException {
        var target = probe.current(drive, expected);
        return target == null ? null : key(target);
    }

    private static String key(Target target) {
        return target.driveRoot() + target.volumeGuid() + ":" + target.serialNumber() + ":" + target.fileSystem();
    }

    @Override
    public DiskSampler.Value capacity(String identity) throws IOException {
        var target = probe.current(drive, expected);
        if (target == null) {
            throw new DiskSampler.IdentityUnavailableException();
        }
        if (!identity.equals(key(target)) || expected != null && !expected.equals(target)) {
            throw new DiskSampler.TargetChangedException();
        }
        return probe.capacity(target.volumeGuid());
    }

    private static final Probe LOCAL = new Win32Probe();

    static class Win32Probe implements Probe {
        Kernel api() {
            if (!Platform.isWindows()) {
                throw new UnsupportedOperationException();
            }
            return Kernel.INSTANCE;
        }

        int lastError() { return Native.getLastError(); }

        @Override
        public Target current(String root) throws IOException {
            return current(root, null);
        }

        @Override
        public Target current(String root, Target expected) throws IOException {
            if (root == null) {
                char[] path = new char[261];
                int length = api().GetWindowsDirectoryW(path, path.length);
                if (length < 3 || length >= path.length) {
                    return null;
                }
                root = new String(path, 0, 3);
            }
            if (!root.matches("[A-Za-z]:\\\\")) {
                return null;
            }
            var mount = new WString(root);
            int type = api().GetDriveTypeW(mount);
            if (expected != null && (type == 4 || type == 5 || type == 6)) {
                throw new DiskSampler.TargetChangedException();
            }
            if (type != 2 && type != 3) {
                return null;
            }
            char[] name = new char[50];
            if (!api().GetVolumeNameForVolumeMountPointW(mount, name, name.length)) {
                throw failure(lastError());
            }
            String guid = Native.toString(name);
            if (!guid.startsWith("\\\\?\\Volume{") || !guid.endsWith("}\\") || guid.length() != 49) {
                return null;
            }
            String text = guid.substring(11, 47);
            UUID id;
            try {
                id = UUID.fromString(text);
            } catch (IllegalArgumentException malformed) {
                return null;
            }
            if (!id.toString().equalsIgnoreCase(text) || id.equals(new UUID(0, 0))) {
                return null;
            }
            // 已确认的冲突不能被后续查询失败或另一字段缺失掩盖。
            if (expected != null && !expected.volumeGuid().equals(id)) {
                throw new DiskSampler.TargetChangedException();
            }
            int[] serial = new int[1];
            char[] fs = new char[64];
            if (!api().GetVolumeInformationW(new WString(guid), null, 0, serial, null, null, fs, fs.length)) {
                throw failure(lastError());
            }
            long number = Integer.toUnsignedLong(serial[0]);
            String fileSystem = Native.toString(fs);
            boolean knownFileSystem = !fileSystem.isBlank() && fileSystem.length() < fs.length;
            if (expected != null && (number != 0 && number != expected.serialNumber()
                    || knownFileSystem && !expected.fileSystem().equalsIgnoreCase(fileSystem))) {
                throw new DiskSampler.TargetChangedException();
            }
            try {
                return new Target(root, id, number, fileSystem);
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }

        @Override
        public DiskSampler.Value capacity(UUID id) throws IOException {
            try (var info = new Memory(96)) {
                info.clear();
                var guid = new WString("\\\\?\\Volume{" + id + "}\\");
                int status = api().GetDiskSpaceInformationW(guid, info);
                if (status != 0) {
                    throw failure(status);
                }
                return decode(info);
            }
        }
    }

    private static IOException failure(int code) {
        return code == 5 || code == 0x80070005 ? new AccessDeniedException("") : new IOException();
    }

    static DiskSampler.Value decode(Memory info) {
        // DISK_SPACE_INFORMATION：11 个 ULONGLONG 后接两个 DWORD。
        long unit = Math.multiplyExact(Integer.toUnsignedLong(info.getInt(88)), Integer.toUnsignedLong(info.getInt(92)));
        return new DiskSampler.Value(Math.multiplyExact(info.getLong(0), unit),
                Math.multiplyExact(info.getLong(32), unit));
    }
}
