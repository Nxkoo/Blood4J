import dev.nxkoo.blood.bindgen.Abi;
import dev.nxkoo.blood.bindgen.BindingGenerator;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Measure three independent generator operations; validate outside each timed section. */
public class AbiBench {
    public static void main(String[] args) throws Throwable {
        Path ast = Path.of(args[0]), ir = Path.of(args[1]);
        String mode = args[2]; // read, verify, legacy-source, full-source
        int warmup = Integer.parseInt(args[3]), samples = Integer.parseInt(args[4]);
        if (warmup < 1 || samples < 1) throw new IllegalArgumentException("Positive sample counts required");
        // One adapter lookup outside all measurements, same invokeExact call shape
        // for baseline/candidate. The old generator has no option parameters.
        MethodType oldShape = MethodType.methodType(String.class, Abi.class, String.class, String.class, String.class);
        MethodHandle emit;
        try {
            var fullShape = oldShape.appendParameterTypes(boolean.class, boolean.class);
            var full = MethodHandles.publicLookup().findStatic(BindingGenerator.class, "source", fullShape);
            boolean extras = mode.equals("full-source");
            emit = MethodHandles.insertArguments(full, 4, extras, extras);
        } catch (NoSuchMethodException old) {
            if (mode.equals("full-source")) throw new IllegalArgumentException("No grouped/workspace generator in baseline");
            emit = MethodHandles.publicLookup().findStatic(BindingGenerator.class, "source", oldShape);
        }
        var expected = Abi.read(ast);
        expected.verifyWindows(ir);
        String expectedSource = (String) emit.invokeExact(expected,"wide","probe","Wide");
        long elapsed = 0, checksum = 0;
        for (int i = -warmup; i < samples; i++) {
            long ns;
            switch(mode) {
                case "read" -> {
                    long t = System.nanoTime();
                    var value = Abi.read(ast);
                    ns = System.nanoTime() - t;
                    if (!value.equals(expected)) throw new AssertionError("ABI read changed");
                    checksum += value.functions().size();
                }
                case "verify" -> {
                    long t = System.nanoTime();
                    expected.verifyWindows(ir);
                    ns = System.nanoTime() - t;
                    checksum += expected.functions().size();
                }
                case "legacy-source", "full-source" -> {
                    long t = System.nanoTime();
                    String source = (String) emit.invokeExact(expected,"wide","probe","Wide");
                    ns = System.nanoTime() - t;
                    if (!source.equals(expectedSource)) throw new AssertionError("Generated source changed");
                    checksum += source.length();
                }
                default -> throw new IllegalArgumentException("Unsupported lane");
            }
            if (ns <= 0) throw new AssertionError("Invalid duration");
            if (i >= 0) elapsed += ns;
        }
        String sourceHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(expectedSource.getBytes(StandardCharsets.UTF_8)));
        System.out.println("ABI " + expected.hash() + " SOURCE " + sourceHash
                + " CHECK " + checksum + " NS " + elapsed);
    }
}
