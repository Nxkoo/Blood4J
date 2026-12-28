package qa.reversefixture;

import static java.lang.Integer.numberOfTrailingZeros;

public final class BitUtility {
    public static final int READ = 1 << 3;
    private static final int WRITE = READ << 2;
    private static final int DIVISOR = 7;
    public static final long WIDE = (1L << 40) | WRITE;
    static final boolean ENABLED = READ < WRITE && WIDE != 0;
    private BitUtility() {}

    public static int index(int value) {
        return numberOfTrailingZeros(value);
    }

    public static int indexWide(long value) {
        return Long.numberOfTrailingZeros(value);
    }

    public static int firstActive(int flags) {
        return Integer.numberOfTrailingZeros(flags & (BitUtility.READ | WRITE));
    }

    public static boolean allowed(int flags) {
        return ENABLED && (flags & WRITE) != 0;
    }

    public static long mix(long value) {
        return (value ^ WIDE) + READ;
    }

    public static int quotient(int value) {
        return value / DIVISOR;
    }
}
