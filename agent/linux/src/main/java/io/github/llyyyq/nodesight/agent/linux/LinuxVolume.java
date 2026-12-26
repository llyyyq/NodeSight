package io.github.llyyyq.nodesight.agent.linux;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import io.github.llyyyq.nodesight.agent.core.DiskSampler;

import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.util.UUID;
import java.util.function.Supplier;

/** 仅用于 Linux x86-64 glibc LP64。描述符由单次采样的 try-with-resources 独占。 */
record LinuxVolume(LibC libc, int fd) implements AutoCloseable {
    private static final long SYS_OPENAT2 = 437;
    private static final long AT_FDCWD = -100;
    private static final long DIRECTORY_FLAGS = 0x10000 | 0x20000 | 0x80000 | 0x800;
    private static final long RESOLVE_NO_SYMLINKS = 4;

    interface LibC extends Library {
        String gnu_get_libc_version();
        long syscall(long number, long base, byte[] path, Memory how, long size);
        int ioctl(int fd, long request, Memory data);
        int fstatvfs(int fd, Memory data);
        int close(int fd);
    }

    private static class Holder {
        static final LibC LIBC = load(Platform.isLinux() && "x86-64".equals(Platform.ARCH)
                && Native.POINTER_SIZE == 8 && Native.LONG_SIZE == 8 && Native.SIZE_T_SIZE == 8
                && ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
                && "UTF-8".equalsIgnoreCase(System.getProperty("sun.jnu.encoding")),
                () -> Native.load("c", LibC.class));
    }

    static LibC systemLibrary() {
        return Holder.LIBC;
    }

    static LibC load(boolean compatible, Supplier<LibC> loader) {
        if (!compatible) {
            throw new UnsupportedOperationException();
        }
        var libc = loader.get();
        String version = libc.gnu_get_libc_version();
        if (version == null || !version.matches("2\\.[0-9]+(\\.[0-9]+)?")) {
            throw new UnsupportedOperationException();
        }
        return libc;
    }

    static LinuxVolume open(LibC libc, String path) throws IOException {
        try (var how = new Memory(24)) {
            // O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK。
            how.setLong(0, DIRECTORY_FLAGS);
            how.setLong(8, 0);
            how.setLong(16, RESOLVE_NO_SYMLINKS);
            byte[] name = (path + '\0').getBytes(StandardCharsets.UTF_8);
            long fd = libc.syscall(SYS_OPENAT2, AT_FDCWD, name, how, how.size());
            if (fd < 0) {
                throw failure(Native.getLastError());
            }
            return new LinuxVolume(libc, Math.toIntExact(fd));
        }
    }

    UUID fileSystemUuid() throws IOException {
        // Linux fs.h: FS_IOC_GETFSUUID = _IOR(0x15, 0, struct fsuuid2)，长度字节后跟原始 UUID。
        try (var data = new Memory(17)) {
            data.clear();
            if (libc.ioctl(fd, 0x80111500L, data) != 0) {
                throw failure(Native.getLastError());
            }
            if (data.getByte(0) != 16) {
                throw new IOException();
            }
            var bytes = data.getByteBuffer(1, 16).order(ByteOrder.BIG_ENDIAN);
            var id = new UUID(bytes.getLong(), bytes.getLong());
            if (id.equals(new UUID(0, 0))) {
                throw new IOException();
            }
            return id;
        }
    }

    DiskSampler.Value read() throws IOException {
        // glibc bits/statvfs.h：LP64 下 11 个 8 字节字段，尾部 24 字节。
        try (var data = new Memory(112)) {
            data.clear();
            if (libc.fstatvfs(fd, data) != 0) {
                throw failure(Native.getLastError());
            }
            return decode(data);
        }
    }

    static DiskSampler.Value decode(Memory data) {
        long unit = data.getLong(8); // f_frsize，不能用 f_bsize
        long blocks = data.getLong(16);
        long free = data.getLong(24);
        long available = data.getLong(32); // f_bavail，排除调用者不能使用的预留空间
        if (data.getLong(0) <= 0 || unit <= 0 || blocks <= 0 || available < 0 || available > free || free > blocks) {
            throw new IllegalArgumentException();
        }
        return new DiskSampler.Value(Math.multiplyExact(unit, blocks), Math.multiplyExact(unit, available));
    }

    @Override
    public void close() throws IOException {
        // 即使 EINTR 也不重试，描述符编号可能已被复用。
        if (libc.close(fd) != 0) {
            throw failure(Native.getLastError());
        }
    }

    private static IOException failure(int errno) {
        return switch (errno) {
            case 1, 13 -> new AccessDeniedException("");
            case 25, 38, 95 -> throw new UnsupportedOperationException();
            default -> new IOException();
        };
    }
}
