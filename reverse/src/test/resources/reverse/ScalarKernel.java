package qa.reversefixture;

public final class ScalarKernel {
    public static int mixInt(int a, int b, int shift) {
        int h = (a + b) ^ (a - b);
        h = h * (b | 1);
        return (h << shift) ^ (a >> shift) ^ (b >>> shift) ^ ~a;
    }

    public static long mixLong(long a, long b, int shift) {
        long h = (a + b) ^ (a - b);
        h = h * (b | 1L);
        return (h << shift) ^ (a >> shift) ^ (b >>> shift) ^ ~a;
    }

    public static int negateInt(int a) {
        return -a;
    }

    public static long negateLong(long a) {
        return -a;
    }

    public static int divideInt(int a) {
        return a / -1;
    }

    public static int modInt(int a) {
        return a % -1;
    }

    public static long divideLong(long a) {
        return a / -1L;
    }

    public static long modLong(long a) {
        return a % -1L;
    }

    public static int divideSeven(int a) {
        return a / 7;
    }

    public static long modSeven(long a) {
        return a % 7L;
    }

    public static long widenAndShift(int a, long b, int shift) {
        return ((long) a << shift) + b;
    }

    public static int narrow(long value) {
        return (int) value;
    }

    private static int step(int value, int i) {
        return (value ^ i) * 33;
    }

    public static int iterate(int seed, int limit) {
        int acc = seed;
        int n = limit & 15;
        for (int i = 0; i < n; i++) {
            if ((i & 1) == 0) {
                acc = step(acc, i);
            } else {
                acc = acc - i;
            }
        }
        while (n > 0) {
            acc = acc + n;
            n--;
        }
        return acc;
    }

    public static long edgeControl(int seed, long extra, long shift) {
        int acc = seed;
        acc += extra;
        for (int i = 0; i < 5; ++i) {
            if (i == 1) continue;
            if (i == (int) (extra & 3L)) break;
            acc ^= seed + i;
        }
        return (acc < 0 ? extra : (long) acc) + (acc >>> shift) + viaPublic(seed);
    }

    private static int viaPublic(int x) {
        return negateInt(x);
    }

    public static long literalBound(long selector) {
        long small = selector < 0 ? -2147483648 : Integer.MIN_VALUE;
        long wide = selector == 1 ? Long.MIN_VALUE : -9223372036854775808L;
        return (wide | 0x4000_0000_0000_0000L) ^ small ^ selector;
    }

    public static boolean flags(int x, boolean enabled) {
        return (enabled && x != 0) || (!enabled && x < 0);
    }
}
