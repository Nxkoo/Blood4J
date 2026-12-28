import java.util.Arrays;
public final class MismatchEquality {
    public static boolean same(byte[] a, byte[] b) { return Arrays.mismatch(a,b)==-1; }
}
