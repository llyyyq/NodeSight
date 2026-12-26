package io.github.llyyyq.nodesight.agent.linux;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import io.github.llyyyq.nodesight.agent.core.DiskSampler;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.util.function.Supplier;

import static io.github.llyyyq.nodesight.agent.linux.LinuxDisk.*;
import static org.junit.jupiter.api.Assertions.*;

class LinuxVolumeSnapshotTest {
    private static final DiskSampler.Value COMPLETE_A = new DiskSampler.Value(100, 80);

    @Test
    void d02StableVolumeRequiresCompleteSnapshot() {
        var store = new PathStore(Change.NONE);
        var sampler = store.sampler();
        assertEquals(COMPLETE_A, sampler.sample());
        assertEquals(COMPLETE_A, sampler.sample());
        store.check(2, 2, 2);
    }

    @Test
    void d02PersistentReplacementMustBeMissing() {
        var store = new PathStore(Change.PERSISTENT);
        assertInstanceOf(DiskSampler.Missing.class, store.sampler().sample());
        assertSame(B, store.path);
        store.check(1, 1, 1);
    }

    @Test
    void d02TemporaryReplacementCannotMixVolumes() {
        var store = new PathStore(Change.TEMPORARY);
        var result = store.sampler().sample();
        assertEquals(20, store.visibleAvailable);
        assertSame(A, store.path);
        assertTrue(result instanceof DiskSampler.Missing || COMPLETE_A.equals(result),
                () -> "Expected complete A or missing, got " + result);
        store.check(1, 1, 1);
    }

    @Test
    void d02OpeningBWhileOuterChecksSeeACannotReadCapacity() {
        var store = new PathStore(Change.AT_OPEN);
        assertInstanceOf(DiskSampler.Missing.class, store.sampler().sample());
        assertSame(A, store.path);
        assertSame(B, store.opened);
        store.check(1, 0, 1);
    }

    @Test
    void d02DescriptorMustMatchMountDeviceInodeAndDirectory() {
        for (var wrong : new Node[]{new Node(36, 2049, 2, true), new Node(35, 2050, 2, true),
                new Node(35, 2049, 3, true), new Node(35, 2049, 2, false)}) {
            var store = new PathStore(Change.NONE);
            store.wrong = wrong;
            assertInstanceOf(DiskSampler.Missing.class, store.sampler().sample());
            store.check(1, 0, 1);
        }
    }

    @Test
    void d02FailuresCloseOnlySuccessfullyOpenedDescriptorsOnce() {
        var denied = new PathStore(Change.NONE);
        denied.openError = 13;
        assertEquals(DiskSampler.Missing.DENIED, denied.sampler().sample());
        denied.check(1, 0, 0);
        var unsupported = new PathStore(Change.NONE);
        unsupported.openError = 38;
        assertEquals(DiskSampler.Missing.UNSUPPORTED, unsupported.sampler().sample());
        unsupported.check(1, 0, 0);
        var hidden = new PathStore(Change.NONE);
        hidden.hideDescriptor = true;
        assertEquals(DiskSampler.Missing.DENIED, hidden.sampler().sample());
        hidden.check(1, 0, 1);
        var failed = new PathStore(Change.NONE);
        failed.statError = true;
        assertEquals(DiskSampler.Missing.READ_FAILED, failed.sampler().sample());
        failed.check(1, 1, 1);
        var invalid = new PathStore(Change.NONE);
        invalid.overflow = true;
        assertEquals(DiskSampler.Missing.INVALID_DATA, invalid.sampler().sample());
        invalid.check(1, 1, 1);
        var interrupted = new PathStore(Change.NONE);
        interrupted.closeError = true;
        assertEquals(DiskSampler.Missing.READ_FAILED, interrupted.sampler().sample());
        interrupted.check(1, 1, 1);
    }

    @Test
    void d02UnsupportedAbiOrLibraryNeverOpens() {
        var store = new PathStore(Change.NONE);
        store.loader = () -> LinuxVolume.load(false, () -> fail());
        assertEquals(DiskSampler.Missing.UNSUPPORTED, store.sampler().sample());
        store.loader = () -> LinuxVolume.load(true, () -> { throw new UnsatisfiedLinkError("private"); });
        assertEquals(DiskSampler.Missing.UNSUPPORTED, store.sampler().sample());
        store.loader = () -> LinuxVolume.load(true, () -> store);
        store.version = "unknown";
        assertEquals(DiskSampler.Missing.UNSUPPORTED, store.sampler().sample());
        store.check(0, 0, 0);
    }

    @Test
    void d02StatvfsUsesFragmentSizeAndCallerAvailableBlocks() {
        try (var data = new Memory(112)) {
            data.clear();
            data.setLong(0, 4096);
            data.setLong(8, 512);
            data.setLong(16, 1L << 32);
            data.setLong(24, 100);
            assertEquals(new DiskSampler.Value(1L << 41, 0), LinuxVolume.decode(data));
            data.setLong(32, 1);
            assertEquals(new DiskSampler.Value(1L << 41, 512), LinuxVolume.decode(data));
            data.setLong(8, 1);
            data.setLong(16, Long.MAX_VALUE);
            data.setLong(24, Long.MAX_VALUE);
            data.setLong(32, Long.MAX_VALUE);
            assertEquals(new DiskSampler.Value(Long.MAX_VALUE, Long.MAX_VALUE), LinuxVolume.decode(data));
            data.setLong(8, 2);
            assertThrows(ArithmeticException.class, () -> LinuxVolume.decode(data));
            for (long[] fields : new long[][]{{0, 1, 1, 1}, {-1, 1, 1, 1}, {1, 0, 0, 0},
                    {1, -1, 0, 0}, {1, 1, -1, 0}, {1, 1, 1, -1}, {1, 1, 2, 1}, {1, 2, 1, 2}}) {
                for (int i = 0; i < fields.length; i++) {
                    data.setLong(8L * (i + 1), fields[i]);
                }
                assertThrows(IllegalArgumentException.class, () -> LinuxVolume.decode(data));
            }
        }
    }

    @Test
    void d02LostDescriptorIdentityAfterSnapshotRejectsResult() {
        var store = new PathStore(Change.NONE);
        store.lostAfterRead = true;
        assertInstanceOf(DiskSampler.Missing.class, store.sampler().sample());
        store.check(1, 1, 1);
    }

    private enum Change { NONE, AT_OPEN, PERSISTENT, TEMPORARY }

    private static final Identity A = new Identity(new Mount(35, 2049, "/", "ext4", "/dev/a"), 2);
    private static final Identity B = new Identity(new Mount(36, 2050, "/", "ext4", "/dev/b"), 3);

    private static final class PathStore implements Access, LinuxVolume.LibC {
        private final Change change;
        private Supplier<LinuxVolume.LibC> loader = () -> this;
        private Identity path = A;
        private Identity opened;
        private Node wrong;
        private int opens, stats, closes;
        private int visibleAvailable;
        private int openError;
        private boolean hideDescriptor, statError, closeError, overflow, lostAfterRead;
        private String version = "2.36";

        PathStore(Change change) {
            this.change = change;
        }

        DiskSampler sampler() {
            return new DiskSampler(new LinuxDisk("/data", this, loader));
        }

        void check(int opens, int stats, int closes) {
            assertEquals(opens, this.opens);
            assertEquals(stats, this.stats);
            assertEquals(closes, this.closes);
        }

        public String gnu_get_libc_version() { return version; }

        public Identity current() { return path; }

        public long syscall(long number, long base, byte[] name, Memory how, long size) {
            assertEquals(437, number);
            assertEquals(-100, base);
            assertEquals(24, size);
            assertEquals(0xB0800, how.getLong(0));
            assertEquals(0, how.getLong(8));
            assertEquals(4, how.getLong(16));
            assertArrayEquals(new byte[]{'/', 'd', 'a', 't', 'a', 0}, name);
            opens++;
            if (openError != 0) {
                Native.setLastError(openError);
                return -1;
            }
            if (change == Change.AT_OPEN) {
                path = B;
            }
            opened = path;
            path = A;
            return 17;
        }

        public Node descriptor(int fd) throws IOException {
            assertEquals(17, fd);
            if (hideDescriptor) {
                throw new AccessDeniedException("private");
            }
            if (lostAfterRead && stats > 0) {
                return new Node(36, 2049, 2, true);
            }
            return wrong != null ? wrong : new Node(opened.mount().id(), opened.mount().device(), opened.inode(), true);
        }

        public int fstatvfs(int fd, Memory data) {
            assertEquals(17, fd);
            assertEquals(112, data.size());
            stats++;
            if (statError) {
                Native.setLastError(5);
                return -1;
            }
            data.setLong(0, 4096);
            data.setLong(8, overflow ? Long.MAX_VALUE : 1);
            data.setLong(16, opened == A ? 100 : 50);
            // 与红测同一交错：总量已取，获取可用量期间路径指向 B，描述符仍指向打开的卷。
            if (change == Change.PERSISTENT || change == Change.TEMPORARY) {
                path = B;
            }
            visibleAvailable = path == A ? 80 : 20;
            data.setLong(24, opened == A ? 90 : 30);
            data.setLong(32, opened == A ? 80 : 20);
            if (change == Change.TEMPORARY) {
                path = A;
            }
            return 0;
        }

        public int close(int fd) {
            assertEquals(17, fd);
            closes++;
            if (closeError) {
                Native.setLastError(4);
                return -1;
            }
            return 0;
        }
    }
}
