package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import io.github.llyyyq.nodesight.agent.core.DiskSampler;

import java.io.IOException;
import java.nio.file.AccessDeniedException;

public final class WindowsDisk implements DiskSampler.Source {
    private interface Kernel extends StdCallLibrary {
        Kernel INSTANCE = Native.load("kernel32", Kernel.class);

        int GetWindowsDirectoryW(char[] path, int size);
        int GetDriveTypeW(WString root);
        boolean GetVolumeNameForVolumeMountPointW(WString root, char[] name, int size);
        int GetDiskSpaceInformationW(WString root, Memory info);
    }

    private final String drive;

    private WindowsDisk(String drive) {
        this.drive = drive;
    }

    public static DiskSampler system() {
        return new DiskSampler(new WindowsDisk(null));
    }

    public static DiskSampler select(String driveRoot) {
        return new DiskSampler(new WindowsDisk(java.util.Objects.requireNonNull(driveRoot)));
    }

    @Override
    public String identity() throws IOException {
        if (!Platform.isWindows()) {
            throw new UnsupportedOperationException();
        }
        String root = drive;
        if (root == null) {
            char[] path = new char[261];
            int length = Kernel.INSTANCE.GetWindowsDirectoryW(path, path.length);
            if (length < 3 || length >= path.length) {
                return null;
            }
            root = new String(path, 0, 3);
        }
        if (!root.matches("[A-Za-z]:\\\\")) {
            return null;
        }
        var mount = new WString(root);
        int type = Kernel.INSTANCE.GetDriveTypeW(mount);
        if (type != 2 && type != 3) { // DRIVE_REMOVABLE / DRIVE_FIXED
            return null;
        }
        char[] guid = new char[50];
        if (!Kernel.INSTANCE.GetVolumeNameForVolumeMountPointW(mount, guid, guid.length)) {
            throw failure(Native.getLastError());
        }
        return Native.toString(guid);
    }

    @Override
    public DiskSampler.Value capacity(String identity) throws IOException {
        // 直接按卷 GUID 读取，避免盘符在调用期间被重新分配。
        try (var info = new Memory(96)) {
            info.clear();
            int status = Kernel.INSTANCE.GetDiskSpaceInformationW(new WString(identity), info);
            if (status != 0) {
                throw failure(status);
            }
            return decode(info);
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
