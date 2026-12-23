package dev.nxkoo.bench;

import demo.bindings.ByteOps;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@State(Scope.Thread)
@BenchmarkMode({Mode.AverageTime, Mode.Throughput})
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 300, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 300, timeUnit = TimeUnit.MILLISECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms128m", "-Xmx256m"})
public class BytesBenchmark {
    @Param({"0", "1024", "65536", "1048576"}) int size;
    private byte[] bytes;
    private Arena arena;
    private MemorySegment segment;

    @Setup public void setup() {
        bytes = new byte[size];
        new Random(417).nextBytes(bytes);
        arena = Arena.ofConfined();
        segment = arena.allocate(Math.max(1, size)).asSlice(0, size);
        segment.copyFrom(MemorySegment.ofArray(bytes));
        long expected = javaLoop();
        if (arrayCopy() != expected || borrowed() != expected || checkedLoop() != expected)
            throw new AssertionError("Unexpected count for size " + size);
    }

    @TearDown public void release() { arena.close(); }

    @Benchmark public long javaLoop() {
        long count = 0;
        for (byte value : bytes) if (value != 0) count++;
        return count;
    }

    @Benchmark public long scalarCalls() {
        long count = 0;
        for (byte value : bytes) count += ByteOps.nonZero(value);
        return count;
    }

    @Benchmark public long arrayCopy() { return ByteOps.countNonZero(bytes); }
    @Benchmark public long borrowed() { return ByteOps.countNonZero(segment); }
    @Benchmark public long checkedLoop() { return ByteOps.checkedCount(segment); }

    @Benchmark public long prepareAndCall() {
        try (var a = Arena.ofConfined()) {
            var nativeBytes = a.allocate(Math.max(1, size)).asSlice(0, size);
            nativeBytes.copyFrom(MemorySegment.ofArray(bytes));
            return ByteOps.countNonZero(nativeBytes);
        }
    }
}
