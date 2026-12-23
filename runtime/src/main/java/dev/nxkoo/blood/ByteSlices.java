package dev.nxkoo.blood;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

/** Call-scoped [u8] storage. Arrays commit on success. Native writes are immediately visible. */
public final class ByteSlices implements AutoCloseable {
    private record Slice(MemorySegment source, MemorySegment bytes, boolean mutable) {}
    private final List<Slice> active = new ArrayList<>();
    private Arena arena;

    public MemorySegment borrow(byte[] array, boolean mutable) {
        MemorySegment source = MemorySegment.ofArray(array);
        checkAliases(source, mutable);
        if (arena == null) arena = Arena.ofConfined();
        MemorySegment copy = arena.allocate(Math.max(1, array.length)).asSlice(0, array.length);
        copy.copyFrom(source);
        active.add(new Slice(source, copy, mutable));
        return copy;
    }

    public MemorySegment borrow(MemorySegment segment, boolean mutable) {
        if (!segment.isNative()) throw new IllegalArgumentException("Expected native memory");
        if (!segment.scope().isAlive() || !segment.isAccessibleBy(Thread.currentThread()))
            throw new IllegalStateException("Segment is closed or inaccessible to this thread");
        if (mutable && segment.isReadOnly()) throw new IllegalArgumentException("Mutable slice requires writable memory");
        if (segment.address() == 0 && segment.byteSize() != 0) throw new IllegalArgumentException("Null pointer with non-zero length");
        checkAliases(segment, mutable);
        active.add(new Slice(segment, segment, mutable));
        return segment;
    }

    private void checkAliases(MemorySegment segment, boolean mutable) {
        for (var prior : active) {
            if ((mutable || prior.mutable) && segment.asOverlappingSlice(prior.source).isPresent())
                throw new IllegalArgumentException("Mutable Blood slices must be disjoint");
        }
    }

    public void commit() {
        for (var s : active) if (s.mutable && !s.source.isNative()) s.source.copyFrom(s.bytes);
    }

    @Override public void close() {
        if (arena != null) arena.close();
        active.clear();
    }
}
