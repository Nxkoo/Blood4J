package dev.nxkoo.blood;

import org.junit.jupiter.api.Test;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.concurrent.FutureTask;
import static org.junit.jupiter.api.Assertions.*;

class ByteSliceWorkspaceTest {
    @Test void workspaceReusesBackingButInvalidatesEveryLeaseAndRetainsRollback() {
        byte[] a = {1, 2, 3, 4}, b = {5, 6, 7};
        MemorySegment escaped;
        long addr;
        try (var workspace = new ByteSliceWorkspace(8)) {
            try (var call = workspace.open()) {
                escaped = call.borrow(a, true);
                addr = escaped.address();
                call.borrow(b, false);
                call.borrow(new byte[]{}, false); // consumes one capacity byte
                assertThrows(IllegalArgumentException.class, () -> call.borrow(new byte[]{9}, false));
                assertThrows(IllegalArgumentException.class, () -> call.borrow(a, false));
                assertThrows(IllegalStateException.class, workspace::open);
                assertThrows(IllegalStateException.class, workspace::close);
                escaped.fill((byte) 99);
                // no commit, representing a refused/trapped native call
            }
            assertArrayEquals(new byte[]{1, 2, 3, 4}, a);
            assertFalse(escaped.scope().isAlive());
            try (var call = workspace.open()) {
                var next = call.borrow(a, true);
                assertEquals(addr, next.address());
                assertArrayEquals(a, next.toArray(java.lang.foreign.ValueLayout.JAVA_BYTE));
                assertThrows(IllegalStateException.class, () -> escaped.fill((byte) 1));
                next.fill((byte) 23);
                call.borrow(b, true).fill((byte) 42);
                call.commit();
            }
            assertArrayEquals(new byte[]{23, 23, 23, 23}, a);
            assertArrayEquals(new byte[]{42, 42, 42}, b);
        }
    }

    @Test void workspaceOwnerAndClosedCallCannotAffectFutureLeases() throws Exception {
        var workspace = new ByteSliceWorkspace(4);
        try (workspace) {
            var old = workspace.open();
            old.close();
            try (var call = workspace.open(); var arena = Arena.ofConfined()) {
                var segment = arena.allocate(5);
                assertSame(segment, call.borrow(segment, true)); // not counted against byte capacity
                var cross = new FutureTask<>(() -> {
                    assertThrows(IllegalStateException.class, workspace::open);
                    assertThrows(IllegalStateException.class, workspace::close);
                    assertThrows(IllegalStateException.class, () -> call.borrow(new byte[]{3}, false));
                    assertThrows(IllegalStateException.class, call::commit);
                    assertThrows(IllegalStateException.class, call::close);
                    return true;
                });
                Thread.ofPlatform().start(cross);
                assertTrue(cross.get());
                assertThrows(IllegalStateException.class, () -> old.borrow(new byte[]{9}, true));
                assertThrows(IllegalStateException.class, old::close);
                assertThrows(IllegalStateException.class, old::commit);
                assertEquals(4, call.borrow(new byte[4], true).byteSize());
            }
        }
        assertThrows(IllegalStateException.class, workspace::open);
        workspace.close();
        assertThrows(IllegalArgumentException.class, () -> new ByteSliceWorkspace(0));
        var virtual = new FutureTask<>(() ->
                assertThrows(IllegalStateException.class, () -> new ByteSliceWorkspace(1)));
        Thread.startVirtualThread(virtual);
        virtual.get();
    }

    @Test void allShortNativeOverlapCombinationsMatchFfmAndDefaultSemantics() {
        try (var arena = Arena.ofConfined(); var workspace = new ByteSliceWorkspace(1)) {
            var storage = arena.allocate(12);
            for (int left = 0; left <= 12; left++)
                for (int llen = 0; llen <= 12 - left; llen++)
                    for (int right = 0; right <= 12; right++)
                        for (int rlen = 0; rlen <= 12 - right; rlen++)
                            for (int mode = 0; mode < 4; mode++) {
                                var a = storage.asSlice(left, llen);
                                var b = storage.asSlice(right, rlen);
                                boolean am = (mode & 1) != 0, bm = (mode & 2) != 0;
                                try (var call = workspace.open()) {
                                    assertSame(a, call.borrow(a, am));
                                    boolean overlap = (am || bm) && b.asOverlappingSlice(a).isPresent();
                                    if (overlap) assertThrows(IllegalArgumentException.class, () -> call.borrow(b, bm));
                                    else assertSame(b, call.borrow(b, bm));
                                }
                            }
        }
    }

    @Test void multipleMixedInputsRetainAliasesAndCommitOnlyMutableArrays() {
        byte[] a={1}, b={2}, c={3}, readOnly={4}, zero={};
        try(var workspace=new ByteSliceWorkspace(8); var arena=Arena.ofConfined()) {
            assertEquals(8,workspace.capacity());
            var nativeMemory=arena.allocate(3);
            try(var call=workspace.open()) {
                call.borrow(nativeMemory.asSlice(0,1),false);
                call.borrow(a,true).fill((byte)11);
                call.borrow(b,true).fill((byte)22);
                call.borrow(readOnly,false).fill((byte)44);
                call.borrow(c,true).fill((byte)33);
                call.borrow(zero,true);
                call.borrow(zero,true);
                assertThrows(IllegalArgumentException.class,()->call.borrow(b,false));
                assertThrows(IllegalArgumentException.class,()->call.borrow(readOnly,true));
                assertThrows(IllegalArgumentException.class,()->call.borrow(nativeMemory,true));
                assertThrows(IllegalArgumentException.class,()->call.borrow(MemorySegment.NULL.reinterpret(2),false));
                assertThrows(IllegalArgumentException.class,()->call.borrow(MemorySegment.ofArray(a),false));
                assertThrows(IllegalArgumentException.class,()->call.borrow(nativeMemory.asReadOnly(),true));
                var right=nativeMemory.asSlice(1,2);
                assertSame(right,call.borrow(right,true));
                call.commit();
                call.commit(); // explicitly committing twice writes the same current snapshot
            }
            assertArrayEquals(new byte[]{11},a);
            assertArrayEquals(new byte[]{22},b);
            assertArrayEquals(new byte[]{33},c);
            assertArrayEquals(new byte[]{4},readOnly);
        }
    }

    @Test void manuallyBorrowedCopiedViewsCannotIntroduceMutableBackingAliases() {
        try (var workspace = new ByteSliceWorkspace(8)) {
            try (var call = workspace.open()) {
                var readOnlySnapshot=call.borrow(new byte[]{1,2},false);
                assertThrows(IllegalArgumentException.class,()->call.borrow(readOnlySnapshot,true));
                assertSame(readOnlySnapshot,call.borrow(readOnlySnapshot,false));
                var mutableSnapshot=call.borrow(new byte[]{3,4},true);
                assertThrows(IllegalArgumentException.class,()->call.borrow(mutableSnapshot,false));
                assertThrows(IllegalArgumentException.class,()->call.borrow(mutableSnapshot,true));
            }
            try (var call = workspace.open()) {
                var first=call.borrow(new byte[]{4,5},false);
                // Explicitly extend a borrowed pointer within this workspace's known
                // backing allocation, then reserve a future conflicting range.
                var future=first.reinterpret(workspace.capacity()).asSlice(2,4);
                assertSame(future,call.borrow(future,true));
                assertThrows(IllegalArgumentException.class,()->call.borrow(new byte[4],true));
                var zero=call.borrow(new byte[]{},false);
                assertEquals(first.address()+2,zero.address(),"failed reservation must not consume capacity");
            }
        }
    }
}
