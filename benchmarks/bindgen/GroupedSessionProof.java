import dev.nxkoo.blood.BloodTrapException;
import dev.nxkoo.blood.ByteSliceWorkspace;
import probe.ByteOps;

import java.lang.foreign.Arena;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

/** Exercise generated grouped wrappers against the real checked Blood byte example. */
public class GroupedSessionProof {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Grouped-session result mismatch");
    }
    private static void expectState(Runnable r) {
        try { r.run(); throw new AssertionError("Expected owner/open rejection"); }
        catch (IllegalStateException expected) {}
    }
    private static void expectArg(Runnable r) {
        try { r.run(); throw new AssertionError("Expected invalid slices rejection"); }
        catch (IllegalArgumentException expected) {}
    }
    private static void expectTrap(Runnable r) {
        try { r.run(); throw new AssertionError("Expected Blood trap"); }
        catch (BloodTrapException expected) { check(expected.symbol().equals("invert_then_fail")); }
    }
    public static void main(String[] args) throws Exception {
        var session = ByteOps.openSession();
        try (session) {
            check(session.nonZero(0) == 0 && session.nonZero(-7) == 1);
            byte[] input = {0, 1, -1};
            check(session.countNonZero(input) == 2);
            session.invert(input);
            check(Arrays.equals(input, new byte[]{-1, -2, 0}));
            byte[] beforeTrap = input.clone();
            expectTrap(() -> session.invertThenFail(input, 99));
            check(Arrays.equals(input, beforeTrap)); // failed array writes do not commit
            check(session.nonZero(0) == 0); // valid zero after failed downcall
            byte[] target = new byte[3];
            session.copyBytes(input, target);
            check(Arrays.equals(input, target));
            try (var arena = Arena.ofConfined()) {
                var nativeBytes = arena.allocateFrom(ValueLayout.JAVA_BYTE, (byte) 0, (byte) 1);
                check(session.countNonZero(nativeBytes) == 1);
                expectTrap(() -> session.invertThenFail(nativeBytes, 99));
                check(nativeBytes.get(ValueLayout.JAVA_BYTE, 0) == (byte) 255); // native writes immediate
                check(session.nonZero(7) == 1);
            }
            expectState(ByteOps::openSession);
            expectState(() -> ByteOps.nonZero(1));
            var failure = new AtomicReference<Throwable>();
            Thread worker = Thread.ofPlatform().start(() -> {
                try {
                    expectState(() -> session.invert(input));
                    expectState(session::close);
                } catch (Throwable problem) { failure.set(problem); }
            });
            worker.join();
            if (failure.get() != null) throw new AssertionError("Thread ownership check failed", failure.get());
            check(Arrays.equals(input, beforeTrap));
            check(session.nonZero(1) == 1); // failed foreign-thread close did not invalidate owner
        }
        expectState(() -> session.nonZero(1));
        session.close();
        check(ByteOps.nonZero(1) == 1); // old static API still usable
        for (int i = 0; i < 64; i++) {
            try (var repeat = ByteOps.openSession()) {
                check(repeat.nonZero(i) == (i == 0 ? 0 : 1));
                byte[] x = {42};
                expectTrap(() -> repeat.invertThenFail(x, 5));
                check(x[0] == 42);
                check(repeat.nonZero(0) == 0);
            }
        }
        try (var workspace = new ByteSliceWorkspace(128)) {
            byte[] array = {0, 1, -1};
            check(ByteOps.countNonZero(workspace, array) == 2);
            expectTrap(() -> ByteOps.invertThenFail(workspace, array, 99));
            check(Arrays.equals(array, new byte[]{0, 1, -1}));
            try (var calls = ByteOps.openSession()) {
                calls.invert(workspace, array);
                check(Arrays.equals(array, new byte[]{-1, -2, 0}));
                byte[] destination = new byte[array.length];
                calls.copyBytes(workspace, array, destination);
                check(Arrays.equals(array, destination));
                expectArg(() -> calls.copyBytes(workspace, array, array));
                expectTrap(() -> calls.invertThenFail(workspace, array, 99));
                check(Arrays.equals(array, destination));
                try (var alreadyBorrowed = workspace.open()) {
                    expectState(() -> calls.countNonZero(workspace, array));
                }
                check(calls.countNonZero(workspace, array) == 2);
                check(calls.nonZero(0) == 0);
            }
            check(ByteOps.countNonZero(workspace, array) == 2);
            var failure = new AtomicReference<Throwable>();
            Thread worker = Thread.ofPlatform().start(() -> {
                try { expectState(() -> ByteOps.invert(workspace, array)); }
                catch (Throwable problem) { failure.set(problem); }
            });
            worker.join();
            if (failure.get() != null) throw new AssertionError("Workspace ownership check failed", failure.get());
            check(Arrays.equals(array, new byte[]{-1, -2, 0}));
            check(ByteOps.countNonZero(workspace, array) == 2);
        }
        System.out.println("Grouped typed FFI, array/native/workspace slices, trap recovery, thread/close guards: PASS");
    }
}
