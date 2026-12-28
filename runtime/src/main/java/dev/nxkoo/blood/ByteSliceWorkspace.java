package dev.nxkoo.blood;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Opt-in bounded reusable native storage for repeated copied-array calls on one platform
 * thread. Each call has its own lifetime; escaped views from a closed call are invalid even
 * though the backing allocation is reused.
 *
 * <p>This is not a global or thread-local pool, is not used by ordinary {@link ByteSlices}
 * calls, and preserves the same explicit commit/rollback contract. An empty array reserves one
 * capacity byte. Direct native borrows consume no workspace capacity.
 */
public final class ByteSliceWorkspace implements AutoCloseable {
    private final Thread owner = Thread.currentThread();
    private final Arena storageArena;
    private final MemorySegment storage;
    private final long capacity;
    private Call active;
    private long used;
    private boolean closed;

    public ByteSliceWorkspace(long capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("Workspace capacity must be positive");
        if (owner.isVirtual()) throw new IllegalStateException("Workspace requires a platform thread");
        this.capacity = capacity;
        Arena allocated = Arena.ofConfined();
        try {
            storage = allocated.allocate(capacity);
        } catch (RuntimeException | Error failure) {
            allocated.close();
            throw failure;
        }
        storageArena = allocated;
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Workspace belongs to another thread");
    }

    private void requireLease(Call call) {
        requireOwner();
        if (closed || active != call) throw new IllegalStateException("Workspace call is not active");
    }

    /** Starts a fresh call. A single call may be open at a time. */
    public Call open() {
        requireOwner();
        if (closed) throw new IllegalStateException("Workspace is closed");
        if (active != null) throw new IllegalStateException("Workspace already has an active call");
        active = new Call();
        return active;
    }

    /** Reserved capacity, in bytes; an empty copied array uses one byte. */
    public long capacity() {
        return capacity;
    }

    private MemorySegment reserve(Call call, long length, Arena lifetime) {
        requireLease(call);
        long reservation = Math.max(1, length);
        if (reservation > capacity - used) throw new IllegalArgumentException("Workspace capacity exceeded");
        // storageArena owns/frees the backing memory. This independent call scope invalidates
        // the view on call.close(), but must never free that backing allocation.
        return storage.asSlice(used, reservation).reinterpret(length, lifetime, null);
    }

    private void release(Call call) {
        requireLease(call);
        active = null;
        used = 0;
    }

    @Override public void close() {
        requireOwner();
        if (closed) return;
        if (active != null) throw new IllegalStateException("Cannot close workspace with an active call");
        storageArena.close();
        closed = true;
    }

    /** One explicit copy/borrow/commit transaction over a bounded workspace. */
    public final class Call implements AutoCloseable {
        // The common one/two-buffer case needs no additional alias record allocations.
        private record Slice(Object source, MemorySegment copy, boolean mutable) {}
        private Object first, second;
        private MemorySegment firstCopy, secondCopy;
        private boolean firstMutable, secondMutable, hasDirectNative;
        private List<Slice> remaining;
        private Arena arena;

        private Call() {}

        public MemorySegment borrow(byte[] array, boolean mutable) {
            requireLease(this);
            Objects.requireNonNull(array, "array");
            checkAliases(array, mutable);
            if (arena == null) arena = Arena.ofConfined();
            MemorySegment copy = reserve(this, array.length, arena);
            // A manually borrowed native range could alias this reserved backing.
            // Reject before writing or consuming reusable capacity.
            if (hasDirectNative) checkAliases(copy, mutable);
            MemorySegment.copy(array, 0, copy, ValueLayout.JAVA_BYTE, 0, array.length);
            used += Math.max(1, array.length);
            recordSlice(array, copy, mutable);
            return copy;
        }

        public MemorySegment borrow(MemorySegment segment, boolean mutable) {
            requireLease(this);
            if (!segment.isNative()) throw new IllegalArgumentException("Expected native memory");
            if (!segment.scope().isAlive() || !segment.isAccessibleBy(Thread.currentThread()))
                throw new IllegalStateException("Segment is closed or inaccessible to this thread");
            if (mutable && segment.isReadOnly()) throw new IllegalArgumentException("Mutable slice requires writable memory");
            if (segment.address() == 0 && segment.byteSize() != 0) throw new IllegalArgumentException("Null pointer with non-zero length");
            checkAliases(segment, mutable);
            recordSlice(segment, null, mutable);
            hasDirectNative = true;
            return segment;
        }

        private void recordSlice(Object source, MemorySegment copy, boolean mutable) {
            if (first == null) {
                first = source; firstCopy = copy; firstMutable = mutable;
            } else if (second == null) {
                second = source; secondCopy = copy; secondMutable = mutable;
            } else {
                if (remaining == null) remaining = new ArrayList<>();
                remaining.add(new Slice(source, copy, mutable));
            }
        }

        private void checkAliases(Object segment, boolean mutable) {
            if (first != null) checkOverlap(first, firstCopy, firstMutable, segment, mutable);
            if (second != null) checkOverlap(second, secondCopy, secondMutable, segment, mutable);
            if (remaining != null) for (var prior : remaining)
                checkOverlap(prior.source, prior.copy, prior.mutable, segment, mutable);
        }

        private static void checkOverlap(Object prior, MemorySegment priorCopy, boolean priorMutable, Object segment, boolean mutable) {
            if (!(mutable || priorMutable)) return;
            // Heap parameters are whole arrays. Their emitted copies can be manually
            // re-borrowed as native views; protect those actual ranges as well.
            if (prior instanceof byte[] bytes) {
                if (bytes == segment && bytes.length != 0 ||
                        segment instanceof MemorySegment other && other.asOverlappingSlice(priorCopy).isPresent())
                    throw new IllegalArgumentException("Mutable Blood slices must be disjoint");
                return;
            }
            if (segment instanceof MemorySegment other &&
                    other.asOverlappingSlice((MemorySegment) prior).isPresent())
                throw new IllegalArgumentException("Mutable Blood slices must be disjoint");
        }

        private static void copyBack(Object source, MemorySegment copy, boolean mutable) {
            if (mutable && source instanceof byte[] array) {
                MemorySegment.copy(copy, ValueLayout.JAVA_BYTE, 0, array, 0, array.length);
            }
        }

        /** Commit mutable copied arrays only after the native trap check succeeds. */
        public void commit() {
            requireLease(this);
            copyBack(first, firstCopy, firstMutable);
            copyBack(second, secondCopy, secondMutable);
            if (remaining != null) for (Slice prior : remaining) copyBack(prior.source, prior.copy, prior.mutable);
        }

        @Override public void close() {
            requireLease(this);
            if (arena != null) arena.close();
            first = second = null;
            firstCopy = secondCopy = null;
            firstMutable = secondMutable = hasDirectNative = false;
            remaining = null;
            release(this);
        }
    }
}
