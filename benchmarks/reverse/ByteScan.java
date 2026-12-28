/** Identical source for HotSpot and both native benchmark executables. */
public final class ByteScan {
    public static long countNonZero(byte[] input) {
        long result = 0L;
        for (int i = 0; i < input.length; i++) {
            if (input[i] != 0) result++;
        }
        return result;
    }

    public static long signedSum(byte[] input) {
        long result = 0L;
        for (int i = 0; i < input.length; i++) {
            result += input[i];
        }
        return result;
    }
}
