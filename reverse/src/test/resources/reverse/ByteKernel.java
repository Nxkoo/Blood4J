package qa.reversefixture;

public final class ByteKernel {
    public static long fingerprint(byte[] bytes, int seed) {
        long state = seed;
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 255;
            if ((v & 7) == 0) continue;
            state = (state ^ v) * 0x0100_0193L;
        }
        return state ^ bytes.length;
    }

    public static long signedSum(byte[] bytes) {
        long sum = 0L;
        for (int i = 0; i < bytes.length; i++) {
            sum += bytes[i];
        }
        return sum;
    }

    public static int untilMinusOne(byte[] bytes) {
        int count = 0;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == -1) break;
            count++;
        }
        return count;
    }

    public static int both(byte[] left, byte[] right) {
        int acc = left.length ^ right.length;
        for (int i = 0; i < left.length; i++) acc = acc * 31 + left[i];
        for (int i = 0; i < right.length; i++) acc = acc * 17 - right[i];
        return acc;
    }
}
