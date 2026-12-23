import demo.bindings.ByteOps;
import demo.bindings.MathOps;
import dev.nxkoo.blood.BloodTrapException;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.*;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;

public final class Contract {
    public static void main(String[] args) throws Exception {
        concurrentLoad();
        scalars();
        arrays();
        borrowed();
        stress();
        System.out.println("PASS " + System.getProperty("os.name") + " " + Runtime.version());
    }

    private static void concurrentLoad() throws Exception {
        var barrier = new CyclicBarrier(8);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var results = new java.util.ArrayList<Future<?>>();
            for (int i = 0; i < 8; i++) {
                final int worker = i;
                results.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    for (int n = 0; n < 500; n++) {
                        int index = n * 8 + worker + 3;
                        if ((worker & 1) == 0) check(ByteOps.nonZero(index) == 1, "bytes first");
                        check(MathOps.add(index, -index) == 0, "valid zero");
                        var trap = expect(BloodTrapException.class, () -> MathOps.elementAt(index));
                        check(trap.code() == 4 && trap.getMessage().contains("index " + index + " "), "trap isolation");
                        check(MathOps.add(20, 22) == 42, "recovery");
                        check(ByteOps.countNonZero(new byte[]{0, 1}) == 1, "other library");
                    }
                    return null;
                }));
            }
            for (Future<?> result : results) result.get(40, TimeUnit.SECONDS);
        }
        System.out.println("Two libraries, 8 workers, 4000 recovered bounds traps");
    }

    private static void scalars() throws Exception {
        MathOps.ping();
        check(MathOps.scale(2.5f, 3f) == 7.5f, "f32");
        check(MathOps.average(3.25, 5.75) == 4.5, "f64");
        check(MathOps.identity(Long.MIN_VALUE) == Long.MIN_VALUE, "i64");
        check(MathOps.elementAt(2) == 33, "i32");
        var task = new FutureTask<>(() -> expect(IllegalStateException.class, () -> MathOps.ping()));
        Thread.startVirtualThread(task);
        task.get(5, TimeUnit.SECONDS);
    }

    private static void arrays() {
        var random = new Random(8021);
        compare(new byte[0]);
        byte[] all = new byte[256];
        for (int i = 0; i < all.length; i++) all[i] = (byte) i;
        compare(all);
        byte[] large = new byte[1 << 20];
        Arrays.fill(large, (byte) 0xff);
        compare(large);
        for (int size : new int[]{1, 7, 15, 16, 17, 31, 32, 33, 63, 64, 65}) {
            byte[] boundary = new byte[size];
            boundary[size - 1] = 1;
            compare(boundary);
        }
        for (int i = 0; i < 200; i++) {
            byte[] data = new byte[random.nextInt(16384)];
            random.nextBytes(data);
            compare(data);
        }
        byte[] data = {1, 2};
        expect(IllegalArgumentException.class, () -> ByteOps.copyBytes(data, data));
        expect(BloodTrapException.class, () -> ByteOps.invertThenFail(data, 3));
        check(Arrays.equals(data, new byte[]{1, 2}), "failed write copied back");
        System.out.println("214 datasets, copied and borrowed");
    }

    private static void compare(byte[] input) {
        byte[] expected = new byte[input.length];
        long count = 0;
        for (int i = 0; i < input.length; i++) {
            expected[i] = (byte) ~input[i];
            if (input[i] != 0) count++;
        }
        check(ByteOps.countNonZero(input) == count, "count");
        var result = new byte[input.length];
        ByteOps.copyBytes(input, result);
        check(Arrays.equals(result, input), "copy");
        ByteOps.invert(result);
        check(Arrays.equals(result, expected), "array write");
        try (var arena = Arena.ofConfined()) {
            var storage = arena.allocate(input.length + 2).fill((byte) 73);
            var slice = storage.asSlice(1, input.length);
            slice.copyFrom(MemorySegment.ofArray(input));
            check(ByteOps.countNonZero(slice.asReadOnly()) == count, "native count");
            ByteOps.invert(slice);
            check(Arrays.equals(slice.toArray(JAVA_BYTE), expected), "native write");
            check(storage.get(JAVA_BYTE, 0) == 73 && storage.get(JAVA_BYTE, input.length + 1) == 73, "sentinels");
        }
    }

    private static void borrowed() throws Exception {
        try (var arena = Arena.ofConfined()) {
            var memory = arena.allocate(8).fill((byte) 5);
            expect(IllegalArgumentException.class, () -> ByteOps.invert(memory.asReadOnly()));
            expect(IllegalArgumentException.class, () -> ByteOps.copyBytes(memory.asSlice(0, 5), memory.asSlice(3, 5)));
            ByteOps.copyBytes(memory.asSlice(0, 4), memory.asSlice(4, 4));
            expect(BloodTrapException.class, () -> ByteOps.invertThenFail(memory, 99));
            check(memory.get(JAVA_BYTE, 0) == (byte) ~5, "native writes before trap");
            var task = new FutureTask<>(() -> expect(IllegalStateException.class, () -> ByteOps.invert(memory)));
            Thread.ofPlatform().start(task);
            task.get(5, TimeUnit.SECONDS);
        }
        var closed = Arena.ofConfined();
        var expired = closed.allocate(4);
        closed.close();
        expect(IllegalStateException.class, () -> ByteOps.countNonZero(expired));
    }

    private static void stress() {
        byte[] data = new byte[16384];
        data[0] = 3;
        var direct = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
            .filter(p -> p.getName().equals("direct")).findFirst().orElseThrow();
        long initial = direct.getMemoryUsed();
        for (int i = 0; i < 20000; i++) check(ByteOps.countNonZero(data) == 1, "buffer reuse");
        long delta = direct.getMemoryUsed() - initial;
        check(delta < 1024 * 1024, "unexpected buffer growth: " + delta);
        System.out.println("20000 copied calls, direct pool delta " + delta + " B");
    }

    private static <T extends RuntimeException> T expect(Class<T> type, Runnable action) {
        try { action.run(); }
        catch (RuntimeException e) {
            if (type.isInstance(e)) return type.cast(e);
            throw e;
        }
        throw new AssertionError("Expected " + type.getName());
    }

    private static void check(boolean result, String subject) {
        if (!result) throw new AssertionError(subject);
    }
}
