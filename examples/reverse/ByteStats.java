public final class ByteStats {
    public static long countNonZero(byte[] input) {
        long count = 0;
        for (int i = 0; i < input.length; i++) {
            if (input[i] != 0) count++;
        }
        return count;
    }

    public static int signedSum(byte[] input) {
        int sum = 0;
        for (int i = 0; i < input.length; i++) {
            sum += input[i];
        }
        return sum;
    }
}
