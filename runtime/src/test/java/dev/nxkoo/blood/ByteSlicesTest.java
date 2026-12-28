package dev.nxkoo.blood;

import org.junit.jupiter.api.Test;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.concurrent.FutureTask;
import static org.junit.jupiter.api.Assertions.*;

class ByteSlicesTest {
    @Test void rejectsInvalidMemory() throws Exception {
        try (var buffers = new ByteSlices()) {
            assertThrows(IllegalArgumentException.class, () -> buffers.borrow(MemorySegment.ofArray(new byte[1]), false));
            var arena = Arena.ofConfined();
            var nativeBytes = arena.allocate(32);
            assertThrows(IllegalArgumentException.class, () -> buffers.borrow(nativeBytes.asReadOnly(), true));
            buffers.borrow(nativeBytes.asSlice(0, 16), false);
            assertThrows(IllegalArgumentException.class, () -> buffers.borrow(nativeBytes.asSlice(8, 16), true));
            buffers.borrow(nativeBytes.asSlice(16, 16), true);
            var other = new FutureTask<>(() -> assertThrows(IllegalStateException.class,
                () -> buffers.borrow(nativeBytes, false)));
            Thread.ofPlatform().start(other);
            other.get();
            arena.close();
            assertThrows(IllegalStateException.class, () -> buffers.borrow(nativeBytes, false));
        }
    }

    @Test void copiesOnlyOnCommit() {
        byte[] bytes = {1, 2};
        try (var buffers = new ByteSlices()) {
            buffers.borrow(bytes, true).fill((byte) 3);
            assertThrows(IllegalArgumentException.class, () -> buffers.borrow(bytes, false));
        }
        assertArrayEquals(new byte[]{1, 2}, bytes);
        try (var buffers = new ByteSlices()) {
            buffers.borrow(bytes, true).fill((byte) 9);
            buffers.commit();
        }
        assertArrayEquals(new byte[]{9, 9}, bytes);
    }

    @Test void refusesCorruptBytes() {
        assertThrows(IllegalStateException.class, () -> NativeModule.extract("bad.dll", new byte[]{3}, "0"));
    }

    @Test void checksLaterSlicesAndCommitsAllOutputs() {
        byte[] left = {1};
        byte[] right = {2};
        try (var buffers = new ByteSlices()) {
            buffers.borrow(new byte[]{0}, false);
            buffers.borrow(left, true).fill((byte) 4);
            buffers.borrow(right, true).fill((byte) 5);
            assertThrows(IllegalArgumentException.class, () -> buffers.borrow(left, false));
            assertThrows(IllegalArgumentException.class, () -> buffers.borrow(right, true));
            buffers.commit();
        }
        assertArrayEquals(new byte[]{4}, left);
        assertArrayEquals(new byte[]{5}, right);
    }

    @Test void emptyHeapArraysAndReadOnlySnapshotsKeepTheirContract() {
        byte[] zero = {};
        byte[] data = {11, 22, 33};
        try (var buffers = new ByteSlices()) {
            var first = buffers.borrow(zero, true);
            var second = buffers.borrow(zero, true);
            assertEquals(0, first.byteSize());
            assertEquals(0, second.byteSize());
            assertNotEquals(0, first.address());
            assertNotEquals(0, second.address());
            var view = buffers.borrow(data, false);
            view.fill((byte) 9); // a trusted native function has its own snapshot
            buffers.borrow(data, false); // multiple read-only snapshots remain valid
            assertThrows(IllegalArgumentException.class, () -> buffers.borrow(data, true));
            buffers.commit();
        }
        assertArrayEquals(new byte[]{11, 22, 33}, data);
    }

    @Test void exactNativeOverlapMatchesFfmForEveryShortRangeAndMutability() {
        try (var arena = Arena.ofConfined()) {
            var storage = arena.allocate(12);
            for (int left = 0; left <= 12; left++)
                for (int llen = 0; llen <= 12 - left; llen++)
                    for (int right = 0; right <= 12; right++)
                        for (int rlen = 0; rlen <= 12 - right; rlen++)
                            for (int mode = 0; mode < 4; mode++) {
                                var a = storage.asSlice(left, llen);
                                var b = storage.asSlice(right, rlen);
                                boolean am = (mode & 1) != 0, bm = (mode & 2) != 0;
                                try (var buffers = new ByteSlices()) {
                                    assertSame(a, buffers.borrow(a, am));
                                    boolean overlap = (am || bm) && b.asOverlappingSlice(a).isPresent();
                                    if (overlap) assertThrows(IllegalArgumentException.class, () -> buffers.borrow(b, bm));
                                    else assertSame(b, buffers.borrow(b, bm));
                                }
                            }
        }
    }

    @Test void defaultCopiedScopesExpireButBorrowedNativeMemoryStaysAlive() {
        byte[] a = {3};
        try (var arena = Arena.ofConfined()) {
            var nativeBytes = arena.allocate(3);
            MemorySegment copy;
            try (var buffers = new ByteSlices()) {
                copy = buffers.borrow(a, true);
                assertSame(nativeBytes, buffers.borrow(nativeBytes, true));
                nativeBytes.fill((byte) 8);
                copy.fill((byte) 4);
            }
            assertArrayEquals(new byte[]{3}, a);
            assertFalse(copy.scope().isAlive());
            assertThrows(IllegalStateException.class, () -> copy.get(java.lang.foreign.ValueLayout.JAVA_BYTE, 0));
            assertTrue(nativeBytes.scope().isAlive());
            assertEquals((byte) 8, nativeBytes.get(java.lang.foreign.ValueLayout.JAVA_BYTE, 0));
        }
    }
}
