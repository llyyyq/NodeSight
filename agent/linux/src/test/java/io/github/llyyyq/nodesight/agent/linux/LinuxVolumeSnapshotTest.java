package io.github.llyyyq.nodesight.agent.linux;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import io.github.llyyyq.nodesight.agent.core.DiskSampler;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.AccessDeniedException;
import java.util.function.Supplier;
import java.util.UUID;
import java.util.List;
import java.nio.ByteOrder;

import static io.github.llyyyq.nodesight.agent.linux.LinuxDisk.*;
import static org.junit.jupiter.api.Assertions.*;

class LinuxVolumeSnapshotTest {
    private static final DiskSampler.Value COMPLETE_A = new DiskSampler.Value(100, 80);

    @Test
    void d02TransientChecksPreserveOnlyLockedInstance() throws IOException {
        var store = new PathStore(Change.NONE);
        var disk = store.disk();
        var saved = disk.bindTarget(store);
        var sampler = disk.openTarget(saved, store);
        var valid = new DiskSampler.Value(100, 80);
        assertEquals(valid, sampler.sample());
        for (int check = 1; check <= 6; check++) {
            for (IOException fault : new IOException[]{null, new AccessDeniedException("private"), new IOException()}) {
                store.untilFault = check;
                store.fault = fault;
                assertInstanceOf(DiskSampler.Missing.class, sampler.sample());
                assertEquals(valid, sampler.sample(), "recheck after stage " + check);
            }
        }
        store.noDescriptor = true;
        assertInstanceOf(DiskSampler.Missing.class, sampler.sample());
        store.noDescriptor = false;
        assertEquals(valid, sampler.sample());
        store.untilFault = 1;
        store.fault = null;
        assertInstanceOf(DiskSampler.Missing.class, sampler.sample());
        store.path = B;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, sampler.sample());
        store.path = A;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, sampler.sample());
        assertEquals(store.opens, store.closes);
    }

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

    private static final UUID FS = new UUID(1, 2);
    private static final Identity REBOOT = new Identity(new Mount(90, 2050, "/", "ext4", "/dev/new"), 2);

    @Test
    void d01ReopenAllowsRenumberingButPinsRunningMount() throws Exception {
        var store = new PathStore(Change.NONE);
        Target target = store.disk().bindTarget(store);
        assertEquals("/data", target.mountPoint());
        assertEquals("/", target.mountRoot());
        assertEquals(FS, target.fileSystemUuid());
        assertFalse(target.toString().contains(FS.toString()));
        store.path = REBOOT;
        var running = store.disk().openTarget(target, store);
        assertEquals(COMPLETE_A, running.sample());
        store.path = A;
        assertInstanceOf(DiskSampler.Missing.class, running.sample());
        store.path = REBOOT;
        assertInstanceOf(DiskSampler.Missing.class, running.sample());
        assertEquals(COMPLETE_A, store.disk().openTarget(target, store).sample());
    }

    @Test
    void d02MissingMountParentFallbackAndPermissionRecovery() throws Exception {
        var store = new PathStore(Change.NONE);
        var saved = store.disk().bindTarget(store);
        store.path = null;
        assertThrows(IOException.class, () -> store.disk().bindTarget(store));
        var running = store.disk().openTarget(saved, store);
        assertInstanceOf(DiskSampler.Missing.class, running.sample());
        store.path = A;
        store.hideDescriptor = true;
        assertEquals(DiskSampler.Missing.DENIED, running.sample());
        store.hideDescriptor = false;
        assertEquals(COMPLETE_A, running.sample());
        for (var wrong : new Identity[]{B, new Identity(A.mount(), 3),
                new Identity(new Mount(35, 2049, "/sub", "ext4", "/dev/a"), 2),
                new Identity(new Mount(35, 2049, "/", "xfs", "/dev/a"), 2)}) {
            store.path = wrong;
            assertInstanceOf(DiskSampler.Missing.class, store.disk().openTarget(saved, store).sample());
        }
        assertEquals(store.opens, store.closes);
    }

    @Test
    void changedUuidBeforeCapacityOutranksMappingFailure() throws IOException {
        checkUuidReplacement(false);
    }

    @Test
    void changedUuidAfterCapacityOutranksMappingFailure() throws IOException {
        checkUuidReplacement(true);
    }

    private void checkUuidReplacement(boolean afterRead) throws IOException {
        for (boolean throwsIo : new boolean[]{false, true}) {
            var store = new PathStore(Change.NONE);
            var disk = store.disk();
            var saved = disk.bindTarget(store);
            Mapping mapping = (mount, id) -> {
                if (!FS.equals(id) && throwsIo) {
                    throw new IOException();
                }
                return FS.equals(id) && store.matches(mount, id);
            };
            var running = disk.openTarget(saved, mapping);
            assertEquals(COMPLETE_A, running.sample());
            var other = new UUID(2, 3);
            if (afterRead) {
                store.uuidAfterRead = other;
            } else {
                store.uuid = other;
            }
            assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
            assertEquals(other, store.uuid);
            int stats = afterRead ? 3 : 2;
            store.check(3, stats, 3);
            var retry = disk.openTarget(saved, mapping);
            assertInstanceOf(DiskSampler.Missing.class, retry.sample());
            store.uuidAfterRead = null;
            store.uuid = FS;
            assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
            store.check(4, stats, 4);
            assertEquals(COMPLETE_A, retry.sample());
            assertEquals(COMPLETE_A, disk.openTarget(saved, mapping).sample());
            store.check(6, stats + 2, 6);
        }
    }

    @Test
    void unconfirmedUuidOrMappingAloneAllowsFullRecheck() throws IOException {
        var store = new PathStore(Change.NONE);
        var disk = store.disk();
        var saved = disk.bindTarget(store);
        for (Mapping failure : List.<Mapping>of((mount, id) -> false,
                (mount, id) -> { throw new IOException(); },
                (mount, id) -> { throw new AccessDeniedException(""); })) {
            assertThrows(IOException.class, () -> disk.bindTarget(failure));
            var running = disk.openTarget(saved, (mount, id) ->
                    store.claims == null ? store.matches(mount, id) : failure.matches(mount, id));
            assertEquals(COMPLETE_A, running.sample());
            store.claims = List.of();
            assertInstanceOf(DiskSampler.Missing.class, running.sample());
            store.claims = null;
            assertEquals(COMPLETE_A, running.sample());
            store.uuidAfterRead = new UUID(0, 0);
            assertInstanceOf(DiskSampler.Missing.class, running.sample());
            store.uuidAfterRead = null;
            store.uuid = FS;
            assertEquals(COMPLETE_A, running.sample());
        }
        assertEquals(store.opens, store.closes);
    }

    @Test
    void d01UuidAndUniqueCurrentMappingAreMandatory() throws Exception {
        var store = new PathStore(Change.NONE);
        var saved = store.disk().bindTarget(store);
        store.uuid = new UUID(2, 3);
        assertInstanceOf(DiskSampler.Missing.class, store.disk().openTarget(saved, store).sample());
        store.uuid = new UUID(0, 0);
        assertThrows(IOException.class, () -> store.disk().bindTarget(store));
        store.uuid = FS;
        store.claims = List.of("b8:1", "b8:2");
        assertThrows(IOException.class, () -> store.disk().bindTarget(store));
        assertInstanceOf(DiskSampler.Missing.class, store.disk().openTarget(saved, store).sample());
        assertFalse(LinuxDisk.unique(2049, 2050, 2049, List.of("b8:1")));
        assertFalse(LinuxDisk.unique(2049, 2049, 2050, List.of("b8:1")));
        assertFalse(LinuxDisk.unique(2049, 2049, 2049, List.of("b8:2")));
        assertFalse(LinuxDisk.unique(2049, 2049, 2049, List.of()));
        assertEquals(store.opens, store.closes);
    }

    @Test
    void d02ObservedReplacementDuringReadInvalidatesInstance() throws Exception {
        var store = new PathStore(Change.NONE);
        var saved = store.disk().bindTarget(store);
        var running = store.disk().openTarget(saved, store);
        assertEquals(COMPLETE_A, running.sample());
        store.change = Change.PERSISTENT;
        assertInstanceOf(DiskSampler.Missing.class, running.sample());
        store.change = Change.NONE;
        store.path = A;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        assertEquals(COMPLETE_A, store.disk().openTarget(saved, store).sample());
        assertEquals(store.opens, store.closes);
    }

    @Test
    void d01ExactMountRootAndPointAreDistinct() throws Exception {
        var store = new PathStore(Change.NONE);
        store.path = new Identity(new Mount(35, 2049, "/dir\\040one", "ext4", "/dev/a"), 2);
        var target = store.disk().bindTarget(store);
        assertEquals("/dir one", target.mountRoot());
        assertEquals("/data", target.mountPoint());
        var elsewhere = new Target("/elsewhere", target.mountRoot(), "ext4", 2, FS);
        assertInstanceOf(DiskSampler.Missing.class, store.disk().openTarget(elsewhere, store).sample());
        assertThrows(IllegalArgumentException.class, () -> new Target("/data/..", "/", "ext4", 2, FS));
        assertThrows(IllegalArgumentException.class, () -> new Target("/data", "/", "ext4", 2, null));
    }

    @Test
    void d02SingleRemoteReplacementInvalidatesLockedVolume() throws IOException {
        String a = "35 1 8:1 / /data rw - ext4 /dev/a rw\n";
        var store = new PathStore(Change.NONE);
        store.table = a;
        var disk = store.disk();
        var target = disk.bindTarget(store);
        var running = disk.openTarget(target, store);
        assertEquals(COMPLETE_A, running.sample());
        store.table = "37 1 0:3 / /data rw - nfs host:/other rw\n";
        assertThrows(IOException.class, () -> disk.bindTarget(store));
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        var retry = disk.openTarget(target, store);
        assertInstanceOf(DiskSampler.Missing.class, retry.sample());
        store.check(2, 2, 2);
        store.table = a;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        store.check(2, 2, 2);
        assertEquals(COMPLETE_A, retry.sample());
        assertEquals(COMPLETE_A, disk.openTarget(target, store).sample());
        store.check(4, 4, 4);
    }

    @Test
    void d02StackedMountInvalidatesLockedInstanceInEitherOrder() throws IOException {
        String a = "35 1 8:1 / /data rw - ext4 /dev/a rw\n";
        String b = "36 1 8:2 / /data rw - ext4 /dev/b rw\n";
        String remote = "37 1 0:3 / /data rw - nfs host:/other rw\n";
        for (String stack : List.of(a + b, b + a, a + remote, remote + a, a + a + b)) {
            var store = new PathStore(Change.NONE);
            store.table = a;
            var disk = store.disk();
            var target = disk.bindTarget(store);
            var running = disk.openTarget(target, store);
            assertEquals(COMPLETE_A, running.sample());
            store.table = stack;
            assertThrows(IOException.class, () -> disk.bindTarget(store));
            assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
            var retry = disk.openTarget(target, store);
            assertInstanceOf(DiskSampler.Missing.class, retry.sample());
            store.table = a;
            assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
            store.check(2, 2, 2);
            store.table = b;
            store.path = B;
            assertInstanceOf(DiskSampler.Missing.class, retry.sample());
            store.path = A;
            store.table = a;
            assertEquals(COMPLETE_A, retry.sample());
            store.table = a + a;
            assertInstanceOf(DiskSampler.Missing.class, retry.sample());
            store.table = "";
            assertInstanceOf(DiskSampler.Missing.class, retry.sample());
            store.table = a;
            assertEquals(COMPLETE_A, retry.sample());
        }
    }

    private static final String ROW = "35 1 8:1 / @ rw - ext4 /dev/a rw\n";
    private static final String OTHER = "37 1 8:2 / @ rw - ext4 /dev/b rw\n";

    @Test
    void duplicateOtherMountStillProvesReplacement() throws IOException {
        checkTableChange(OTHER + OTHER);
        checkTableChange("invalid\n" + OTHER);
    }

    @Test
    void differentMountWithEmptySourceStillProvesReplacement() throws IOException {
        checkTableChange("37 1 0:9 / @ rw - tmpfs  rw\n");
    }

    private void checkTableChange(String rows) throws IOException {
        var table = new Table();
        var disk = table.disk();
        var saved = disk.bindTarget(table.store);
        var running = disk.openTarget(saved, table.store);
        assertEquals(COMPLETE_A, running.sample());
        int before = table.paths;
        table.rows = rows;
        assertInstanceOf(DiskSampler.Missing.class, running.sample());
        table.rows = ROW;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        assertEquals(before, table.paths);
        table.store.check(2, 2, 2);
    }

    @Test
    void insufficientMountEvidenceAllowsRecheck() throws IOException {
        var table = new Table();
        var disk = table.disk();
        var running = disk.openTarget(disk.bindTarget(table.store), table.store);
        assertEquals(COMPLETE_A, running.sample());
        for (String rows : List.of("", ROW + ROW, OTHER.replace("@", "@/other"),
                ROW + "37 1 8:2 / @ rw\n", ROW + OTHER.replace(" - ", " "),
                ROW + OTHER.replace("8:2", "8:x"), ROW + OTHER.replace("37 ", "0 "),
                ROW + OTHER.replace("37 ", "9".repeat(30) + " "),
                ROW + OTHER.replace("8:2", "4294967296:1"))) {
            table.rows = rows;
            assertInstanceOf(DiskSampler.Missing.class, running.sample());
            table.rows = ROW;
            assertEquals(COMPLETE_A, running.sample());
        }
    }

    @Test
    void persistentFieldsCheckedBeforeOpeningOnFirstAttempt() throws IOException {
        var table = new Table();
        var disk = table.disk();
        var saved = new Target("/data", "/root one", "ext4", 2, FS);
        var running = disk.openTarget(saved, table.store);
        String valid = ROW.replace(" / @", " /root\\040one @");
        for (String rows : List.of(ROW, valid.replace("ext4", "xfs"))) {
            table.rows = rows;
            assertInstanceOf(DiskSampler.Missing.class, running.sample());
            assertEquals(0, table.paths);
        }
        table.rows = valid;
        table.inode = 3;
        assertInstanceOf(DiskSampler.Missing.class, running.sample());
        table.store.check(0, 0, 0);
        table.inode = 2;
        assertEquals(COMPLETE_A, running.sample());
        table.store.check(1, 1, 1);
    }

    @Test
    void postReadMountConflictPrecedesFailedMappingAndClose() throws IOException {
        for (boolean closeError : List.of(false, true)) {
            var table = new Table();
            var store = table.store;
            var disk = table.disk();
            var saved = disk.bindTarget(store);
            var running = disk.openTarget(saved, store);
            assertEquals(COMPLETE_A, running.sample());
            store.afterRead = () -> {
                table.rows = OTHER;
                store.claims = List.of();
                store.closeError = closeError;
            };
            assertInstanceOf(DiskSampler.Missing.class, running.sample());
            store.check(3, 3, 3);
            store.afterRead = null;
            store.claims = null;
            store.closeError = false;
            table.rows = ROW;
            assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
            store.check(3, 3, 3);
            assertEquals(COMPLETE_A, disk.openTarget(saved, store).sample());
            store.check(4, 4, 4);
        }
    }

    @Test
    void descriptorConflictBeforePostReadMappingIsPermanent() throws IOException {
        var store = new PathStore(Change.NONE);
        var disk = store.disk();
        var running = disk.openTarget(disk.bindTarget(store), store);
        assertEquals(COMPLETE_A, running.sample());
        store.afterRead = () -> {
            store.wrong = new Node(37, 2049, 2, true);
            store.claims = List.of();
        };
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        store.afterRead = null;
        store.wrong = null;
        store.claims = null;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        store.check(3, 3, 3);
    }

    @Test
    void validDifferentUuidPrecedesUnavailableDescriptorAndClose() throws IOException {
        var store = new PathStore(Change.NONE);
        var disk = store.disk();
        var running = disk.openTarget(disk.bindTarget(store), store);
        assertEquals(COMPLETE_A, running.sample());
        store.afterRead = () -> {
            store.uuid = new UUID(2, 3);
            store.hideDescriptor = true;
            store.closeError = true;
        };
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        store.afterRead = null;
        store.uuid = FS;
        store.hideDescriptor = false;
        store.closeError = false;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        store.check(3, 3, 3);
    }

    @Test
    void finalCheckStillRejectsReplacementDuringMapping() throws IOException {
        var table = new Table();
        var store = table.store;
        var disk = table.disk();
        Mapping swap = (mount, uuid) -> {
            if (store.stats > 0) {
                table.rows = OTHER;
            }
            return store.matches(mount, uuid);
        };
        assertThrows(IOException.class, () -> disk.bindTarget(swap));
        store.check(1, 1, 1);
        table.rows = ROW;
        var saved = disk.bindTarget(store);
        var running = disk.openTarget(saved, (mount, uuid) -> {
            if (store.stats == 4) {
                table.rows = OTHER;
            }
            return store.matches(mount, uuid);
        });
        assertEquals(COMPLETE_A, running.sample());
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        table.rows = ROW;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        store.check(4, 4, 4);
    }

    @Test
    void unobservedTransientOverlayDoesNotInvalidatePinnedDescriptor() throws IOException {
        var store = new PathStore(Change.NONE);
        var disk = store.disk();
        var running = disk.openTarget(disk.bindTarget(store), store);
        assertEquals(COMPLETE_A, running.sample());
        // 只在 fstatvfs 桩内部切换再恢复，所有身份检查均读到 A。
        store.change = Change.TEMPORARY;
        assertEquals(COMPLETE_A, running.sample());
        assertEquals(20, store.visibleAvailable);
        store.change = Change.NONE;
        assertEquals(COMPLETE_A, running.sample());
        store.check(4, 4, 4);
    }

    @Test
    void postReadMappingOrCloseFailureAloneAllowsRecovery() throws IOException {
        var store = new PathStore(Change.NONE);
        var disk = store.disk();
        var running = disk.openTarget(disk.bindTarget(store), store);
        assertEquals(COMPLETE_A, running.sample());
        store.afterRead = () -> store.claims = List.of();
        assertEquals(DiskSampler.Missing.READ_FAILED, running.sample());
        store.afterRead = null;
        store.claims = null;
        assertEquals(COMPLETE_A, running.sample());
        store.closeError = true;
        assertEquals(DiskSampler.Missing.READ_FAILED, running.sample());
        store.closeError = false;
        assertEquals(COMPLETE_A, running.sample());
        store.check(6, 6, 6);
    }

    private enum Fault { DENIED, IO, DEVICE, FD }

    private static final class Table extends Proc {
        private static final Path ROOT = Path.of(java.io.File.separatorChar == '\\' ? "C:/data" : "/data");
        private final PathStore store = new PathStore(Change.NONE);
        private String rows;
        private long inode = 2;
        private int paths;
        private int id = 35;
        private int changeAt, lookups;
        private boolean changed, injected;
        private Fault fault;

        Table() {
            super(ROOT, true);
        }

        LinuxDisk disk() {
            return new LinuxDisk("/data", this, () -> store);
        }

        @Override
        BufferedReader reader(String file) {
            boolean descriptor = file.equals("/proc/self/fdinfo/17");
            if (descriptor == (fault == Fault.FD)) {
                injected = ++lookups == changeAt;
            }
            boolean other = injected && changed;
            String row = descriptor ? "mnt_id: " + (other ? 37 : id)
                    : (other ? "37 1 8:2" : id + " 1 8:1") + " / " + ROOT.toString().replace("\\", "\\134")
                    + " rw - ext4 /dev/" + (other ? "b" : "a") + " rw";
            if (!descriptor && rows != null) {
                row = rows.replace("@", ROOT.toString().replace("\\", "\\134"));
            }
            return new BufferedReader(new StringReader(row));
        }

        private int failedLookups;

        @Override
        Path realPath() throws IOException {
            paths++;
            if (injected && fault == Fault.DENIED) {
                failedLookups++;
                throw new AccessDeniedException("");
            }
            return ROOT;
        }

        @Override
        Node attributes(Path path, long mount, LinkOption... options) throws IOException {
            if (injected) {
                failedLookups++;
                if (fault == Fault.DEVICE) {
                    return new Node(mount, 999, 2, true);
                }
                throw new IOException();
            }
            return new Node(mount, 2049, inode, true);
        }

        void inject(Fault fault, int step, boolean changed) {
            this.fault = fault;
            this.changed = changed;
            changeAt = step;
            lookups = 0;
            injected = false;
        }
    }

    @Test
    void mountRecordPrecedesPathFailures() throws IOException {
        for (var fault : List.of(Fault.DENIED, Fault.IO, Fault.DEVICE)) {
            for (int step = 1; step <= 6; step++) {
                checkObservation(fault, step);
            }
        }
    }

    @Test
    void descriptorMountIdPrecedesAttributeFailure() throws IOException {
        checkObservation(Fault.FD, 1);
        checkObservation(Fault.FD, 2);
        checkObservation(Fault.FD, 3);
    }

    private void checkObservation(Fault fault, int step) throws IOException {
        var table = new Table();
        var disk = table.disk();
        var saved = disk.bindTarget(table.store);
        var running = disk.openTarget(saved, table.store);
        assertEquals(COMPLETE_A, running.sample());
        table.inject(fault, step, true);
        assertInstanceOf(DiskSampler.Missing.class, running.sample());
        assertEquals(step, table.lookups);
        table.inject(null, 0, false);
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, running.sample());
        assertEquals(0, table.failedLookups);
        int opens = 2 + (fault == Fault.FD || step >= 3 ? 1 : 0);
        int stats = 2 + ((fault == Fault.FD ? step >= 2 : step >= 4) ? 1 : 0);
        table.store.check(opens, stats, opens);
        assertEquals(COMPLETE_A, disk.openTarget(saved, table.store).sample());
        table.store.check(opens + 1, stats + 1, opens + 1);
    }

    @Test
    void sameMountCanRecoverAndFailedFirstAttemptDoesNotPinId() throws IOException {
        for (var fault : Fault.values()) {
            var table = new Table();
            var disk = table.disk();
            var saved = disk.bindTarget(table.store);
            var running = disk.openTarget(saved, table.store);
            table.inject(fault, fault == Fault.FD ? 3 : 6, false);
            assertInstanceOf(DiskSampler.Missing.class, running.sample());
            table.id = 73;
            table.inject(null, 0, false);
            assertEquals(COMPLETE_A, running.sample());
            table.inject(fault, 1, false);
            assertInstanceOf(DiskSampler.Missing.class, running.sample());
            table.inject(null, 0, false);
            assertEquals(COMPLETE_A, running.sample());
            assertEquals(2, table.failedLookups);
            assertEquals(table.store.opens, table.store.closes);
        }
    }

    private enum Change { NONE, AT_OPEN, PERSISTENT, TEMPORARY }

    private static final Identity A = new Identity(new Mount(35, 2049, "/", "ext4", "/dev/a"), 2);
    private static final Identity B = new Identity(new Mount(36, 2050, "/", "ext4", "/dev/b"), 3);

    private static final class PathStore implements Access, LinuxVolume.LibC, Mapping {
        private Change change;
        private Supplier<LinuxVolume.LibC> loader = () -> this;
        private Identity path = A;
        private Identity opened;
        private Node wrong;
        private int opens, stats, closes;
        private int visibleAvailable;
        private int openError;
        private boolean noDescriptor, hideDescriptor, statError, closeError, overflow, lostAfterRead;
        private String version = "2.36";

        PathStore(Change change) {
            this.change = change;
        }

        private UUID uuid = FS;
        private UUID uuidAfterRead;
        private Runnable afterRead;
        private List<String> claims;

        LinuxDisk disk() {
            return new LinuxDisk("/data", this, loader);
        }

        DiskSampler sampler() {
            return new DiskSampler(disk());
        }

        public boolean matches(Mount mount, UUID id) {
            long device = mount.device();
            return id.equals(uuid) && LinuxDisk.unique(device, device, device,
                    claims != null ? claims : List.of(device == 2049 ? "b8:1" : "b8:2"));
        }

        public int ioctl(int fd, long request, Memory data) {
            assertEquals(17, fd);
            assertEquals(0x80111500L, request);
            data.setByte(0, (byte) 16);
            data.getByteBuffer(1, 16).order(ByteOrder.BIG_ENDIAN)
                    .putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
            return 0;
        }

        void check(int opens, int stats, int closes) {
            assertEquals(opens, this.opens);
            assertEquals(stats, this.stats);
            assertEquals(closes, this.closes);
        }

        public String gnu_get_libc_version() { return version; }

        private String table;

        private int untilFault;
        private IOException fault;

        public Identity current(String expected, Target saved) throws IOException {
            if (untilFault > 0 && --untilFault == 0) {
                if (fault != null) {
                    throw fault;
                }
                return null;
            }
            if (table == null) {
                return path;
            }
            var mount = LinuxDisk.observeMount(new java.io.BufferedReader(new java.io.StringReader(table)), "/data", expected, saved);
            return mount == null ? null : new Identity(mount, path.inode());
        }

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
            if (change == Change.AT_OPEN) {
                path = A;
            }
            return 17;
        }

        public Node descriptor(int fd, long expectedId) throws IOException {
            assertEquals(17, fd);
            if (noDescriptor) {
                return null;
            }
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
            if (uuidAfterRead != null) {
                uuid = uuidAfterRead;
            }
            if (statError) {
                Native.setLastError(5);
                return -1;
            }
            data.setLong(0, 4096);
            data.setLong(8, overflow ? Long.MAX_VALUE : 1);
            data.setLong(16, opened != B ? 100 : 50);
            // 与红测同一交错：总量已取，获取可用量期间路径指向 B，描述符仍指向打开的卷。
            if (change == Change.PERSISTENT || change == Change.TEMPORARY) {
                path = B;
            }
            visibleAvailable = path == A ? 80 : 20;
            data.setLong(24, opened != B ? 90 : 30);
            data.setLong(32, opened != B ? 80 : 20);
            if (change == Change.TEMPORARY) {
                path = A;
            }
            if (afterRead != null) {
                afterRead.run();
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
