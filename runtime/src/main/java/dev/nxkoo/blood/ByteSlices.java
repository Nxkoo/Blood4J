package dev.nxkoo.blood;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

/** Call-scoped [u8] storage. Arrays commit on success. Native writes are immediately visible. */
public final class ByteSlices implements AutoCloseable {
    private record Slice(MemorySegment source, MemorySegment bytes, boolean mutable) {}
    private Slice first;
    private List<Slice> remaining;
    private Arena arena;

    public MemorySegment borrow(byte[] array, boolean mutable) {
        MemorySegment source = MemorySegment.ofArray(array);
        checkAliases(source, mutable);
        if (arena == null) arena = Arena.ofConfined();
        MemorySegment copy = arena.allocate(Math.max(1, array.length)).asSlice(0, array.length);
        copy.copyFrom(source);
        recordSlice(new Slice(source, copy, mutable));
        return copy;
    }

    public MemorySegment borrow(MemorySegment segment, boolean mutable) {
        if (!segment.isNative()) throw new IllegalArgumentException("Expected native memory");
        if (!segment.scope().isAlive() || !segment.isAccessibleBy(Thread.currentThread()))
            throw new IllegalStateException("Segment is closed or inaccessible to this thread");
        if (mutable && segment.isReadOnly()) throw new IllegalArgumentException("Mutable slice requires writable memory");
        if (segment.address() == 0 && segment.byteSize() != 0) throw new IllegalArgumentException("Null pointer with non-zero length");
        checkAliases(segment, mutable);
        recordSlice(new Slice(segment, segment, mutable));
        return segment;
    }

    private void recordSlice(Slice slice) {
        if (first == null) first = slice;
        else {
            if (remaining == null) remaining = new ArrayList<>();
            remaining.add(slice);
        }
    }

    private void checkAliases(MemorySegment segment, boolean mutable) {
        if (first != null) checkOverlap(first, segment, mutable);
        if (remaining != null) for (var prior : remaining) checkOverlap(prior, segment, mutable);
    }

    private static void checkOverlap(Slice prior, MemorySegment segment, boolean mutable) {
        if ((mutable || prior.mutable) && segment.asOverlappingSlice(prior.source).isPresent())
            throw new IllegalArgumentException("Mutable Blood slices must be disjoint");
    }

    private static void copyBack(Slice s) {
        if (s.mutable && !s.source.isNative()) s.source.copyFrom(s.bytes);
    }

    public void commit() {
        if (first != null) copyBack(first);
        if (remaining != null) remaining.forEach(ByteSlices::copyBack);
    }

    @Override public void close() {
        if (arena != null) arena.close();
        first = null;
        remaining = null;
    }
}
