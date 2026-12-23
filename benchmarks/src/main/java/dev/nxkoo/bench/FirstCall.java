package dev.nxkoo.bench;

import demo.bindings.ByteOps;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 0)
@Measurement(iterations = 1)
@Fork(5)
public class FirstCall {
    @Benchmark public long loadAndCount() { return ByteOps.countNonZero(new byte[1024]); }
}
