import dev.nxkoo.blood.BloodLibrary;
import probe.ByteOps;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;

/** One identical native function in static, generated grouped, and manual guarded modes. */
public class GroupedSessionBench {
    private interface Loop {
        long run(int n) throws Throwable;
    }
    private static int arg(int i) { return (i ^ 417) & 1023; }
    private static long expected(int n) {
        long sum = 0;
        for (int i = 0; i < n; i++) sum += arg(i) == 0 ? 0 : 1;
        return sum;
    }
    public static void main(String[] args) throws Throwable {
        String mode = args[0];
        int warmups = Integer.parseInt(args[1]), iterations = Integer.parseInt(args[2]);
        if (warmups < 1 || iterations < 1) throw new IllegalArgumentException("Expected positive pass counts");
        Loop loop = switch (mode) {
            case "static" -> n -> {
                long sum = 0;
                for (int i = 0; i < n; i++) sum += ByteOps.nonZero(arg(i));
                return sum;
            };
            case "grouped" -> n -> {
                long sum = 0;
                try (var calls = ByteOps.openSession()) {
                    for (int i = 0; i < n; i++) sum += calls.nonZero(arg(i));
                }
                return sum;
            };
            case "manual" -> {
                // Same compiled Blood export; handle resolved once, outside timed calls.
                var lib = BloodLibrary.load(Path.of(args[3]));
                var fn = lib.resolve("non_zero", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
                yield n -> {
                    long sum = 0;
                    try (var calls = lib.attach()) {
                        for (int i = 0; i < n; i++) {
                            calls.requireActive();
                            int result = (int) fn.invokeExact(arg(i));
                            calls.checkTrap("non_zero");
                            sum += result;
                        }
                    }
                    return sum;
                };
            }
            default -> throw new IllegalArgumentException("Unknown mode");
        };
        long want = expected(warmups);
        if (loop.run(warmups) != want) throw new AssertionError("Warmup result mismatch");
        long start = System.nanoTime();
        long result = loop.run(iterations);
        long elapsed = System.nanoTime() - start;
        if (result != expected(iterations) || elapsed <= 0) throw new AssertionError("Timed result mismatch");
        System.out.println("CHECK " + result + " NS " + elapsed);
    }
}
