package dev.nxkoo.blood;

import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.IntBinaryOperator;

/** Runs in a disposable JVM. Also executable on a JRE without Gradle or JUnit. */
public final class NativeProbe {
    private static final int WORKERS = 8;
    private static final int ITERATIONS = 500;

    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        BloodLibrary library = BloodLibrary.load(file);
        switch (args[1]) {
            case "recovery" -> recovery(library);
            case "missing" -> missing(library, file);
            case "lifecycle" -> lifecycle(library, file);
            case "concurrency" -> concurrency(library);
            case "hotScopes" -> hotScopes(library);
            default -> throw new IllegalArgumentException(args[1]);
        }
        System.out.println("PASS " + args[1] + " " + System.getProperty("os.name") + " " + Runtime.version());
    }

    private static void recovery(BloodLibrary library) {
        try (var session = library.attach()) {
            var add = session.bindIntBinary("add");
            var at = session.bindUnsignedLongToInt("element_at");
            check(add.applyAsInt(20, 22) == 42, "initial sum");
            check(add.applyAsInt(-1, 1) == 0, "legitimate zero");
            check(at.applyAsInt(2) == 33, "valid index");
            var error = expect(BloodTrapException.class, () -> at.applyAsInt(9));
            check(error.code() > 0 && error.symbol().equals("element_at"), "trap metadata");
            check(error.getMessage().contains("bounds_check"), error.getMessage());
            check(add.applyAsInt(20, 22) == 42, "sum after trap");
            var second = expect(BloodTrapException.class, () -> at.applyAsInt(17));
            check(error.getMessage().contains("index 9 ") && second.getMessage().contains("index 17 "),
                "native error text must be copied");
            check(at.applyAsInt(1) == 22, "same symbol after trap");
            check(add.applyAsInt(-1, 1) == 0, "zero after recovery");
            System.out.println("42 -> 0 -> " + error.getMessage() + " -> 42");
        }
    }

    private static void missing(BloodLibrary library, Path file) throws Exception {
        try {
            BloodLibrary.load(file.resolveSibling("definitely-absent-blood4j-library"));
            throw new AssertionError("absent library accepted");
        } catch (NoSuchFileException expected) {
            check(expected.getFile().contains("definitely-absent"), "missing file context");
        }
        try (var session = library.attach()) {
            var error = expect(IllegalArgumentException.class, () -> session.bindIntBinary("absent_symbol"));
            check(error.getMessage().contains("absent_symbol") && error.getMessage().contains(file.getFileName().toString()),
                "missing symbol context");
            check(session.bindIntBinary("add").applyAsInt(41, 1) == 42, "valid symbol after missing one");
        }
    }

    private static void lifecycle(BloodLibrary library, Path file) throws Exception {
        check(library == BloodLibrary.load(file.toRealPath()), "duplicate image");
        var session = library.attach();
        IntBinaryOperator add;
        try (session) {
            add = session.bindIntBinary("add");
            expect(IllegalStateException.class, library::attach);
            var other = new FutureTask<Void>(() -> {
                expect(IllegalStateException.class, () -> add.applyAsInt(1, 1));
                expect(IllegalStateException.class, session::close);
                return null;
            });
            Thread.ofPlatform().start(other);
            other.get(5, TimeUnit.SECONDS);
            var virtual = new FutureTask<>(() -> expect(IllegalStateException.class, library::attach));
            Thread.startVirtualThread(virtual);
            check(virtual.get(5, TimeUnit.SECONDS).getMessage().contains("platform"), "virtual thread guard");
            check(add.applyAsInt(21, 21) == 42, "owner still attached");
        }
        session.close();
        expect(IllegalStateException.class, () -> add.applyAsInt(20, 22));
        expect(IllegalStateException.class, () -> session.bindIntBinary("add"));
        try (var next = library.attach()) {
            check(next.bindUnsignedLongToInt("element_at").applyAsInt(0) == 11, "reattach");
        }
    }

    private static void hotScopes(BloodLibrary library) throws Exception {
        var type = java.lang.foreign.FunctionDescriptor.of(
            java.lang.foreign.ValueLayout.JAVA_INT,
            java.lang.foreign.ValueLayout.JAVA_INT,
            java.lang.foreign.ValueLayout.JAVA_INT);
        var raw = library.resolve("add", type);
        BloodLibrary.Session previous = null;
        IntBinaryOperator previousAdd = null;
        for (int iteration = 0; iteration < 64; iteration++) {
            BloodLibrary.Session current = library.attach();
            try (current) {
                current.requireActive();
                if (previous != null) {
                    expect(IllegalStateException.class, previous::requireActive);
                    IntBinaryOperator stale = previousAdd;
                    expect(IllegalStateException.class, () -> stale.applyAsInt(1, 2));
                    previous.close(); // must not clear this thread's newer attachment
                }
                expect(IllegalStateException.class, library::attach);
                var wrongThread = new FutureTask<>(() -> expect(IllegalStateException.class, current::requireActive));
                Thread.ofPlatform().start(wrongThread);
                wrongThread.get(5, TimeUnit.SECONDS);
                // The raw generated path guards owner/open before downcall, and
                // always reads native trap state immediately after the target.
                current.requireActive();
                try {
                    int value = (int) raw.invokeExact(iteration, -iteration);
                    current.checkTrap("add");
                    check(value == 0, "checked generated zero");
                } catch (Throwable failure) {
                    throw new AssertionError("direct scoped invocation", failure);
                }
                for (int i = 0; i < 8; i++) {
                    expect(IllegalArgumentException.class, () -> current.bindIntBinary("absent_symbol"));
                    var add = current.bindIntBinary("add");
                    var at = current.bindUnsignedLongToInt("element_at");
                    check(add.applyAsInt(i, -i) == 0, "repeated fixed binding zero");
                    var trap = expect(BloodTrapException.class, () -> at.applyAsInt(500L));
                    check(trap.code() > 0 && trap.getMessage().contains("index 500 "), "trap after cached binding");
                    check(at.applyAsInt(2) == 33 && add.applyAsInt(40, 2) == 42, "recovery after cached binding");
                    previousAdd = add;
                }
            }
            current.close(); // owner can close idempotently
            expect(IllegalStateException.class, current::requireActive);
            previous = current;
        }
        System.out.println("64 scoped attachments, 512 cached-bind traps and recoveries");
    }

    private static void concurrency(BloodLibrary library) throws Exception {
        var start = new CyclicBarrier(WORKERS);
        try (var pool = Executors.newFixedThreadPool(WORKERS)) {
            var futures = new ArrayList<Future<Void>>();
            for (int worker = 0; worker < WORKERS; worker++) {
                int id = worker;
                futures.add(pool.submit(() -> {
                    try (var session = library.attach()) {
                        var add = session.bindIntBinary("add");
                        var at = session.bindUnsignedLongToInt("element_at");
                        start.await(10, TimeUnit.SECONDS);
                        for (int i = 0; i < ITERATIONS; i++) {
                            long index = 100L + id + (long) i * WORKERS;
                            var error = expect(BloodTrapException.class, () -> at.applyAsInt(index));
                            check(error.getMessage().contains("index " + index + " "), "cross-thread trap: " + error);
                            check(add.applyAsInt(id, -id) == 0, "zero after thread-local trap");
                            check(at.applyAsInt(i % 3) == (i % 3 + 1) * 11, "read after thread-local trap");
                        }
                    }
                    return null;
                }));
            }
            for (var future : futures) future.get(25, TimeUnit.SECONDS);
        }
        System.out.println(WORKERS + " threads, " + WORKERS * ITERATIONS + " isolated traps and recoveries");
    }

    private static <T extends RuntimeException> T expect(Class<T> type, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException error) {
            if (type.isInstance(error)) return type.cast(error);
            throw error;
        }
        throw new AssertionError("Expected " + type.getName());
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
