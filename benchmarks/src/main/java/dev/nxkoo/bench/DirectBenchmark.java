package dev.nxkoo.bench;

import demo.bindings.ByteOps;
import dev.nxkoo.blood.BloodLibrary;
import dev.nxkoo.blood.NativeModule;
import org.openjdk.jmh.annotations.*;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.Properties;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** Same DLL and input as the generated calls, with one session for the whole trial. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms128m", "-Xmx256m"})
public class DirectBenchmark {
    private static final BloodLibrary LIB = library();
    private static final FunctionDescriptor TYPE = FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_LONG);
    private static final MethodHandle COUNT = LIB.resolve("count_non_zero", TYPE);
    private static final MethodHandle CHECKED = LIB.resolve("checked_count", TYPE);

    @Param({"0", "1024", "65536", "1048576"}) int size;
    private Arena arena;
    private MemorySegment data;
    private BloodLibrary.Session session;

    private static BloodLibrary library() {
        var meta = new Properties();
        String path = "/META-INF/blood4j/bytes/" + NativeModule.platform() + "/manifest.properties";
        try (var in = ByteOps.class.getResourceAsStream(path)) {
            meta.load(in);
            return NativeModule.load(ByteOps.class, "bytes", meta.getProperty("abi"), NativeModule.CURRENT_COMPILER);
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Setup public void setup() throws Throwable {
        byte[] bytes = new byte[size];
        new Random(417).nextBytes(bytes);
        arena = Arena.ofConfined();
        data = arena.allocate(Math.max(1, size)).asSlice(0, size);
        data.copyFrom(MemorySegment.ofArray(bytes));
        long expected = ByteOps.countNonZero(data);
        session = LIB.attach();
        if (direct() != expected || directChecked() != expected) throw new AssertionError("Incorrect native result");
    }

    @TearDown public void close() {
        session.close();
        arena.close();
    }

    @Benchmark public long direct() throws Throwable {
        long result = (long) COUNT.invokeExact(data, data.byteSize());
        session.checkTrap("count_non_zero");
        return result;
    }

    @Benchmark public long directChecked() throws Throwable {
        long result = (long) CHECKED.invokeExact(data, data.byteSize());
        session.checkTrap("checked_count");
        return result;
    }
}
