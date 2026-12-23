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
}
