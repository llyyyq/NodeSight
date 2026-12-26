package io.github.llyyyq.nodesight.agent.windows;

import com.sun.jna.Memory;
import com.sun.jna.WString;
import io.github.llyyyq.nodesight.agent.core.DiskSampler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.util.UUID;

import static io.github.llyyyq.nodesight.agent.core.DiskSampler.*;
import static io.github.llyyyq.nodesight.agent.windows.WindowsDisk.*;
import static org.junit.jupiter.api.Assertions.*;

class WindowsDiskTargetTest implements Probe {
    private final Target original = new Target("Q:\\", new UUID(1, 2), 0xffffffffL, "NTFS");
    private Target current = original;
    private boolean denied;
    private boolean swap;
    private int reads;

    private int untilFault;
    private IOException fault;

    public Target current(String root) throws IOException {
        if (untilFault > 0 && --untilFault == 0) {
            if (fault != null) {
                throw fault;
            }
            return null;
        }
        if (denied) {
            throw new AccessDeniedException("private");
        }
        return current;
    }

    @Test
    void d02TransientChecksPreserveOnlyLockedInstance() throws IOException {
        var sampler = reopen(original, this);
        var valid = new DiskSampler.Value(100, 80);
        assertEquals(valid, sampler.sample());
        for (int check = 1; check <= 3; check++) {
            for (IOException fault : new IOException[]{null, new AccessDeniedException("private"), new IOException()}) {
                untilFault = check;
                this.fault = fault;
                assertInstanceOf(DiskSampler.Missing.class, sampler.sample());
                assertEquals(valid, sampler.sample(), "recheck after stage " + check);
            }
        }
        untilFault = 1;
        this.fault = null;
        assertInstanceOf(DiskSampler.Missing.class, sampler.sample());
        current = new Target(original.driveRoot(), original.volumeGuid(), 8, "NTFS");
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, sampler.sample());
        current = original;
        assertEquals(DiskSampler.Missing.TARGET_CHANGED, sampler.sample());
    }

    public Value capacity(UUID guid) {
        assertTrue(original.volumeGuid().equals(guid));
        reads++;
        if (swap) {
            current = new Target(original.driveRoot(), guid, 9, "NTFS");
        }
        return new Value(100, 80);
    }

    @Test
    void d01ReopenRejectsReformatRemapAndChangedType() throws Exception {
        var saved = bind(original.driveRoot(), this);
        assertEquals(new Value(100, 80), reopen(saved, this).sample());
        current = new Target(original.driveRoot(), original.volumeGuid(), 7, "NTFS");
        assertInstanceOf(Missing.class, reopen(saved, this).sample());
        current = new Target(original.driveRoot(), original.volumeGuid(), original.serialNumber(), "ReFS");
        assertInstanceOf(Missing.class, reopen(saved, this).sample());
        current = new Target(original.driveRoot(), new UUID(2, 3), original.serialNumber(), "NTFS");
        assertInstanceOf(Missing.class, reopen(saved, this).sample());
        assertEquals(1, reads);
    }

    @Test
    void d02TemporaryAbsenceDenialAndMidReadSwap() {
        current = null;
        assertThrows(IOException.class, () -> bind(original.driveRoot(), this));
        DiskSampler sampler = reopen(original, this);
        assertInstanceOf(Missing.class, sampler.sample());
        current = original;
        denied = true;
        assertEquals(Missing.DENIED, sampler.sample());
        denied = false;
        assertEquals(new Value(100, 80), sampler.sample());
        swap = true;
        assertInstanceOf(Missing.class, sampler.sample());
        swap = false;
        current = original;
        assertEquals(Missing.TARGET_CHANGED, sampler.sample());
    }

    @Test
    void d01RejectIncompleteRecords() {
        assertThrows(IllegalArgumentException.class, () -> new Target("Q:", original.volumeGuid(), 1, "NTFS"));
        assertThrows(IllegalArgumentException.class, () -> new Target("Q:\\", new UUID(0, 0), 1, "NTFS"));
        assertThrows(IllegalArgumentException.class, () -> new Target("Q:\\", original.volumeGuid(), -1, "NTFS"));
        assertThrows(IllegalArgumentException.class, () -> new Target("Q:\\", original.volumeGuid(), 1, ""));
        assertFalse(original.toString().contains(original.volumeGuid().toString()));
    }

    private enum Fault {
        NONE, REMOTE, CDROM, RAM, UNKNOWN, ABSENT, REMOVABLE, NAME_FAILURE, INVALID_GUID, ZERO_GUID,
        OTHER_DENIED, OTHER_IO, OTHER_ZERO, INFO_FAILURE, NO_SERIAL, NO_FS, UNTERMINATED,
        SERIAL_ONLY, SERIAL_BAD_FS, FS_ONLY, SAME_SERIAL_BAD_FS
    }

    private final class Calls extends Win32Probe implements Kernel {
        private static final String A = "\\\\?\\Volume{00000000-0000-0001-0000-000000000002}\\";
        private static final String B = "\\\\?\\Volume{00000000-0000-0001-0000-000000000003}\\";
        int types, names, infos, capacities;
        int at;
        Fault fault = Fault.NONE;

        void inject(int stage, Fault failure) {
            at = types + stage;
            fault = failure;
        }

        private Fault active() { return types == at ? fault : Fault.NONE; }

        @Override Kernel api() { return this; }
        @Override int lastError() { return active() == Fault.OTHER_DENIED ? 5 : 1117; }
        public int GetWindowsDirectoryW(char[] path, int size) { return fail(); }

        public int GetDriveTypeW(WString root) {
            assertEquals(original.driveRoot(), root.toString());
            types++;
            return switch (active()) {
                case UNKNOWN -> 0;
                case ABSENT -> 1;
                case REMOVABLE -> 2;
                case REMOTE -> 4;
                case CDROM -> 5;
                case RAM -> 6;
                default -> 3;
            };
        }

        public boolean GetVolumeNameForVolumeMountPointW(WString root, char[] name, int size) {
            names++;
            String path = switch (active()) {
                case OTHER_DENIED, OTHER_IO, OTHER_ZERO, NAME_FAILURE -> B;
                case INVALID_GUID -> A.replace('1', 'x');
                case ZERO_GUID -> A.replace('1', '0').replace('2', '0');
                default -> A;
            };
            path.getChars(0, path.length(), name, 0);
            return active() != Fault.NAME_FAILURE;
        }

        public boolean GetVolumeInformationW(WString root, char[] label, int length, int[] serial,
                                             int[] max, int[] flags, char[] type, int size) {
            infos++;
            serial[0] = switch (active()) {
                case NO_SERIAL, FS_ONLY, OTHER_ZERO -> 0;
                case SERIAL_ONLY, SERIAL_BAD_FS, INFO_FAILURE -> 7;
                default -> -1;
            };
            String fs = switch (active()) {
                case NO_FS, SERIAL_ONLY -> "";
                case UNTERMINATED -> "x".repeat(size);
                case SERIAL_BAD_FS, SAME_SERIAL_BAD_FS -> "bad/name";
                case FS_ONLY, INFO_FAILURE -> "ReFS";
                default -> "nTfS";
            };
            fs.getChars(0, fs.length(), type, 0);
            return active() != Fault.INFO_FAILURE && active() != Fault.OTHER_DENIED && active() != Fault.OTHER_IO;
        }

        public int GetDiskSpaceInformationW(WString root, Memory info) {
            assertEquals(A, root.toString());
            capacities++;
            info.setLong(0, 100);
            info.setLong(32, 80);
            info.setInt(88, 1);
            info.setInt(92, 1);
            return 0;
        }
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = {"REMOTE", "CDROM", "RAM", "OTHER_DENIED", "OTHER_IO",
            "OTHER_ZERO", "SERIAL_ONLY", "SERIAL_BAD_FS", "FS_ONLY", "SAME_SERIAL_BAD_FS"})
    void d02LockedConflictCannotRecoverWhenOriginalReturns(Fault fault) {
        // 同一 GUID 和非零序列号下，完整返回的异名即使不能保存为新记录，也能证明冲突。
        if (fault == Fault.SAME_SERIAL_BAD_FS) {
            assertThrows(IllegalArgumentException.class, () -> new Target(original.driveRoot(),
                    original.volumeGuid(), original.serialNumber(), "bad/name"));
        }
        for (int stage = 1; stage <= 3; stage++) {
            var calls = new Calls();
            var sampler = reopen(original, calls);
            var context = fault + " stage " + stage;
            assertEquals(new Value(100, 80), sampler.sample());
            calls.inject(stage, fault);
            var conflict = sampler.sample();
            var returned = sampler.sample();
            assertEquals(Missing.TARGET_CHANGED, returned, context);
            assertEquals(Missing.TARGET_CHANGED, conflict, context);
            assertEquals(3 + stage, calls.types, context);
            assertEquals(stage == 3 ? 2 : 1, calls.capacities, context);
            boolean typeConflict = fault == Fault.REMOTE || fault == Fault.CDROM || fault == Fault.RAM;
            boolean guidConflict = fault == Fault.OTHER_DENIED || fault == Fault.OTHER_IO || fault == Fault.OTHER_ZERO;
            assertEquals(calls.types - (typeConflict ? 1 : 0), calls.names, context);
            assertEquals(calls.names - (guidConflict ? 1 : 0), calls.infos, context);
            assertEquals(new Value(100, 80), reopen(original, calls).sample());
        }
    }

    @Test
    void d02IncompleteEvidenceRecoversAndFailedCallsIgnoreOutputSlots() {
        var calls = new Calls();
        var sampler = reopen(original, calls);
        var valid = new Value(100, 80);
        assertEquals(valid, sampler.sample());
        for (var fault : new Fault[]{Fault.UNKNOWN, Fault.ABSENT, Fault.NAME_FAILURE, Fault.INVALID_GUID,
                Fault.ZERO_GUID, Fault.INFO_FAILURE, Fault.NO_SERIAL, Fault.NO_FS, Fault.UNTERMINATED}) {
            for (int stage = 1; stage <= 3; stage++) {
                int before = calls.capacities;
                int names = calls.names;
                int infos = calls.infos;
                calls.inject(stage, fault);
                assertInstanceOf(Missing.class, sampler.sample());
                assertEquals(before + (stage == 3 ? 1 : 0), calls.capacities);
                boolean unknownType = fault == Fault.UNKNOWN || fault == Fault.ABSENT;
                boolean noGuid = fault == Fault.NAME_FAILURE || fault == Fault.INVALID_GUID || fault == Fault.ZERO_GUID;
                assertEquals(names + stage - (unknownType ? 1 : 0), calls.names);
                assertEquals(infos + stage - (unknownType || noGuid ? 1 : 0), calls.infos);
                assertEquals(valid, sampler.sample(), fault + " stage " + stage);
            }
        }
        calls.inject(1, Fault.REMOVABLE);
        assertEquals(valid, sampler.sample());
    }

    @Test
    void d01OnlyCompleteReadLocksAndBindingChecksTwice() throws IOException {
        for (int stage = 1; stage <= 3; stage++) {
            var calls = new Calls();
            var sampler = reopen(original, calls);
            calls.inject(stage, Fault.OTHER_ZERO);
            assertInstanceOf(Missing.class, sampler.sample());
            assertEquals(new Value(100, 80), sampler.sample());
        }
        var calls = new Calls();
        assertEquals(original, bind(original.driveRoot(), calls));
        assertEquals(2, calls.infos);
        calls.inject(2, Fault.FS_ONLY);
        var failure = assertThrows(IOException.class, () -> bind(original.driveRoot(), calls));
        assertNull(failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(0, calls.capacities);
    }
}
