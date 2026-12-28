import java.nio.file.Files;
import java.nio.file.Path;

public final class JavaBench {
    private static long evaluate(byte[] bytes, boolean count) {
        return count ? ByteScan.countNonZero(bytes) : ByteScan.signedSum(bytes);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 && args.length != 5) throw new IllegalArgumentException("argument count");
        boolean count = switch (args[1]) {
            case "countNonZero" -> true;
            case "signedSum" -> false;
            default -> throw new IllegalArgumentException("unknown kernel");
        };
        Path input = Path.of(args[0]);
        if (!Files.isRegularFile(input) || Files.size(input) < 1 || Files.size(input) > (8L << 20))
            throw new IllegalArgumentException("expected a regular input file (1 byte to 8 MiB)");
        byte[] bytes = Files.readAllBytes(input);
        if (args[2].equals("cold") && args.length == 3) {
            System.out.println(evaluate(bytes, count));
            return;
        }
        if (!args[2].equals("warm") || args.length != 5) throw new IllegalArgumentException("mode");
        int warm = Integer.parseInt(args[3]);
        int measured = Integer.parseInt(args[4]);
        if (warm < 1 || measured < 1 || warm > 256 || measured > 256)
            throw new IllegalArgumentException("iteration range");
        long check = 0L;
        int at = 314159 % bytes.length;
        long start = 0L;
        for (int i = 0; i < warm + measured; i++) {
            if (i == warm) {
                start = System.nanoTime();
                check = 0L;
            }
            byte original = bytes[at];
            bytes[at] = (byte)(original ^ 1);
            long value = evaluate(bytes, count);
            bytes[at] = original;
            check = check * 33L + value;
            at = (int)((at + 104729L + (value & 7L)) % bytes.length);
        }
        long elapsed = System.nanoTime() - start;
        System.out.println("CHECK " + Long.toUnsignedString(check) + " NS " + elapsed);
    }
}
