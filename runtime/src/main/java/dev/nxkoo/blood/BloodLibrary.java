package dev.nxkoo.blood;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntBinaryOperator;
import java.util.function.LongToIntFunction;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Loads trusted Blood 0.0.23 cdylibs. Each real path is loaded
 * once. The native runtime installs thread-exit callbacks, so the library must
 * remain mapped even after an individual Java session ends.
 */
public final class BloodLibrary {
    private static final ConcurrentHashMap<Path, BloodLibrary> IMAGES = new ConcurrentHashMap<>();
    private static final int TRAP_BUFFER_BYTES = 1024; // __blood_export_err in Blood 0.0.23
    private static final FunctionDescriptor INT_BINARY = FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT);
    private static final FunctionDescriptor UNSIGNED_LONG_TO_INT = FunctionDescriptor.of(JAVA_INT, JAVA_LONG);
    private final Path path;
    private final SymbolLookup symbols;
    private final MethodHandle enter, leave, lastTrap, trapCode, trapMessage;
    private final ThreadLocal<Boolean> attached = new ThreadLocal<>();
    // Fixed-signature successful bindings only: arbitrary public resolve() descriptors
    // and missing symbols are not memoized.
    private final ConcurrentHashMap<String, MethodHandle> intBinaryTargets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, MethodHandle> unsignedLongTargets = new ConcurrentHashMap<>();

    public static BloodLibrary load(Path file) throws IOException {
        Path real = file.toRealPath();
        return IMAGES.computeIfAbsent(real, BloodLibrary::new);
    }

    private BloodLibrary(Path path) {
        this.path = path;
        symbols = SymbolLookup.libraryLookup(path, Arena.global());
        var readInt = FunctionDescriptor.of(JAVA_INT);
        enter = resolve("blood_thread_enter", readInt);
        leave = resolve("blood_thread_leave", FunctionDescriptor.ofVoid());
        lastTrap = resolve("blood_cdylib_last_trap", readInt);
        trapCode = resolve("blood_last_trap_code", readInt);
        trapMessage = resolve("blood_last_trap_msg", FunctionDescriptor.of(ADDRESS));
    }

    /** Resolve an export using its verified C ABI. An incorrect descriptor can crash the VM. */
    public MethodHandle resolve(String name, FunctionDescriptor type) {
        var address = symbols.find(name).orElseThrow(() ->
            new IllegalArgumentException("Missing native symbol '" + name + "' in " + path));
        return Linker.nativeLinker().downcallHandle(address, type);
    }

    private MethodHandle fixedBinding(ConcurrentHashMap<String, MethodHandle> targets, String symbol,
                                      FunctionDescriptor descriptor) {
        MethodHandle target = targets.get(symbol);
        return target != null ? target : targets.computeIfAbsent(symbol, key -> resolve(key, descriptor));
    }

    /** Attach the calling platform thread for a group of calls. Close on that same thread. */
    public Session attach() {
        if (Thread.currentThread().isVirtual()) {
            throw new IllegalStateException("Blood trap state requires a platform thread");
        }
        if (Boolean.TRUE.equals(attached.get())) {
            throw new IllegalStateException("Thread already attached to " + path);
        }
        try {
            int status = (int) enter.invokeExact();
            if (status != 0) throw new IllegalStateException("blood_thread_enter returned " + status);
        } catch (Throwable t) {
            throw propagate(t);
        }
        attached.set(true);
        return new Session();
    }

    private int checked(String symbol, int result) throws Throwable {
        // A valid zero and a refused call have identical return values.
        if ((int) lastTrap.invokeExact() == 0) return result;
        int code = (int) trapCode.invokeExact();
        MemorySegment pointer = (MemorySegment) trapMessage.invokeExact();
        String text = pointer.address() == 0 ? "No native detail"
            : pointer.reinterpret(TRAP_BUFFER_BYTES).getString(0);
        throw new BloodTrapException(symbol, code, text);
    }

    private static RuntimeException propagate(Throwable t) {
        if (t instanceof RuntimeException exception) return exception;
        if (t instanceof Error error) throw error;
        return new IllegalStateException("Unexpected native invocation failure", t);
    }

    public final class Session implements AutoCloseable {
        private final Thread owner = Thread.currentThread();
        private boolean closed;

        private Session() {}

        private void requireOwner() {
            if (Thread.currentThread() != owner) {
                throw new IllegalStateException("Blood session belongs to another thread");
            }
        }

        private void checkOpen() {
            requireOwner();
            if (closed) throw new IllegalStateException("Blood session is closed");
        }

        /** Guard a generated or manual downcall before invoking its native target. */
        public void requireActive() {
            checkOpen();
        }

        /** Read this thread's trap record immediately after a generated downcall. */
        public void checkTrap(String symbol) {
            checkOpen();
            try {
                checked(symbol, 0);
            } catch (Throwable failure) {
                throw propagate(failure);
            }
        }

        /** The symbol must have C signature int32_t(int32_t, int32_t). */
        public IntBinaryOperator bindIntBinary(String symbol) {
            checkOpen();
            MethodHandle target = fixedBinding(intBinaryTargets, symbol, INT_BINARY);
            return (a, b) -> {
                checkOpen();
                try {
                    return checked(symbol, (int) target.invokeExact(a, b));
                } catch (Throwable t) {
                    throw propagate(t);
                }
            };
        }

        /** The symbol must have C signature int32_t(uint64_t). */
        public LongToIntFunction bindUnsignedLongToInt(String symbol) {
            checkOpen();
            MethodHandle target = fixedBinding(unsignedLongTargets, symbol, UNSIGNED_LONG_TO_INT);
            return index -> {
                checkOpen();
                try {
                    return checked(symbol, (int) target.invokeExact(index));
                } catch (Throwable t) {
                    throw propagate(t);
                }
            };
        }

        @Override
        public void close() {
            requireOwner();
            if (closed) return;
            closed = true;
            try {
                leave.invokeExact();
            } catch (Throwable t) {
                throw propagate(t);
            } finally {
                attached.set(false);
            }
        }
    }
}
