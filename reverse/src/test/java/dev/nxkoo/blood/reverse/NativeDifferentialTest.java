package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class NativeDifferentialTest {
    private static final int[] INT_EDGES = {
        Integer.MIN_VALUE, Integer.MIN_VALUE + 1, -0x12345678, -64, -7, -2, -1, 0, 1, 2, 7, 63,
        0x12345678, Integer.MAX_VALUE - 1, Integer.MAX_VALUE
    };
    private static final long[] LONG_EDGES = {
        Long.MIN_VALUE, Long.MIN_VALUE + 1, -0x123456789ABCDEFL, -65, -7, -2, -1, 0, 1, 2, 7, 63, 64,
        0x123456789ABCDEFL, Long.MAX_VALUE - 1, Long.MAX_VALUE,
        0x8000_0000L, 0xFFFF_FFFFL, 0x1_0000_0001L
    };
    private static final int[] SHIFTS = {
        Integer.MIN_VALUE, -129, -65, -64, -63, -33, -32, -31, -1,
        0, 1, 30, 31, 32, 33, 62, 63, 64, 65, 129, Integer.MAX_VALUE
    };
    private static final long SEED = 0xB100D4_4A7A21L;
    @TempDir Path temp;

    @Test
    void wrapAndAllShiftKindsMatchARealJvmAcrossChunkBoundaries() throws Exception {
        var ints = new ArrayList<Object[]>();
        var longs = new ArrayList<Object[]>();
        for (int i = 0; i < INT_EDGES.length; i++) {
            for (int shift : SHIFTS) {
                ints.add(row(INT_EDGES[i], INT_EDGES[INT_EDGES.length - i - 1], shift));
            }
        }
        for (int i = 0; i < LONG_EDGES.length; i++) {
            for (int shift : SHIFTS) {
                longs.add(row(LONG_EDGES[i], LONG_EDGES[LONG_EDGES.length - i - 1], shift));
            }
        }
        var random = new SplittableRandom(SEED);
        for (int i = 0; i < 592; i++) {
            ints.add(row(random.nextInt(), random.nextInt(), random.nextInt()));
            longs.add(row(random.nextLong(), random.nextLong(), random.nextInt()));
        }
        try (var oracle = oracle()) {
            verify(oracle, "mixInt", ints);
            verify(oracle, "mixLong", longs);
        }
    }

    @Test
    void signedDivisionRemainderAndNegationMatchAtMinValueAndAcrossZero() throws Exception {
        var random = new SplittableRandom(SEED ^ 0x71);
        var ints = new ArrayList<Object[]>();
        var longs = new ArrayList<Object[]>();
        for (int v : INT_EDGES) ints.add(row(v));
        for (long v : LONG_EDGES) longs.add(row(v));
        for (int i = 0; i < 128; i++) {
            ints.add(row(random.nextInt()));
            longs.add(row(random.nextLong()));
        }
        try (var oracle = oracle()) {
            for (String name : List.of("negateInt", "divideInt", "modInt", "divideSeven")) {
                verify(oracle, name, ints);
            }
            for (String name : List.of("negateLong", "divideLong", "modLong", "modSeven")) {
                verify(oracle, name, longs);
            }
        }
    }

    @Test
    void castsLoopBranchesAndBooleanParametersMatchTheJvm() throws Exception {
        var widened = new ArrayList<Object[]>();
        var narrowed = new ArrayList<Object[]>();
        var looped = new ArrayList<Object[]>();
        var bools = new ArrayList<Object[]>();
        var edge = new ArrayList<Object[]>();
        for (int v : INT_EDGES) {
            bools.add(row(v, false));
            bools.add(row(v, true));
            for (int shift : SHIFTS) {
                widened.add(row(v, LONG_EDGES[Math.floorMod(shift, LONG_EDGES.length)], shift));
                looped.add(row(v, shift));
                edge.add(row(v, LONG_EDGES[Math.floorMod(shift, LONG_EDGES.length)], (long) shift));
            }
        }
        for (long v : LONG_EDGES) narrowed.add(row(v));
        var random = new SplittableRandom(SEED ^ 0x5c);
        for (int i = 0; i < 256; i++) {
            widened.add(row(random.nextInt(), random.nextLong(), random.nextInt()));
            narrowed.add(row(random.nextLong()));
            looped.add(row(random.nextInt(), random.nextInt()));
            edge.add(row(random.nextInt(), random.nextLong(), random.nextLong()));
        }
        try (var oracle = oracle()) {
            verify(oracle, "widenAndShift", widened);
            verify(oracle, "narrow", narrowed);
            verify(oracle, "iterate", looped);
            verify(oracle, "flags", bools);
            verify(oracle, "edgeControl", edge);
            verify(oracle, "literalBound", narrowed);
            try (var flags = new NativeRunner(null).compile(oracle.translation(), "flags")) {
                assertThrows(IllegalArgumentException.class, () -> flags.run(List.of("2147483648", "true")));
                assertThrows(IllegalArgumentException.class, () -> flags.run(List.of("7", "maybe")));
                assertThrows(IllegalArgumentException.class, () -> flags.run(List.of("7")));
            }
        }
    }

    @Test
    void publicCliExportsAndRunsAndNativeExecutableRunsWithoutJava() throws Exception {
        Path space = Files.createDirectory(temp.resolve("paths with spaces"));
        Path source = Files.writeString(space.resolve("Probe.java"),
            "public class Probe { public static int add(int left, int right) { return left + right; } }",
            StandardCharsets.UTF_8);
        Path out = space.resolve("generated file.blood");
        var exported = cli("export", "--source", source.toString(), "--class", "Probe", "--output", out.toString());
        assertEquals(0, exported.exit(), exported.stderr());
        assertEquals(JavaToBlood.translate(source, "Probe"), Files.readString(out));
        Path pkg = space.resolve("portable export");
        var packaged = cli("export", "--source", source.toString(), "--class", "Probe", "--package-dir", pkg.toString());
        assertEquals(0, packaged.exit(), packaged.stderr());
        assertTrue(Files.isRegularFile(pkg.resolve("package.blood")), "A standalone Blood package requires a manifest");

        var run = cli("run", "--source", source.toString(), "--class", "Probe", "--method", "add",
            "--arg", "20", "--arg", "22");
        assertEquals(0, run.exit(), run.stderr());
        assertEquals("42", run.stdout().strip());

        Path executable = space.resolve(isWindows() ? "standalone build.exe" : "standalone build");
        var build = cli("build", "--source", source.toString(), "--class", "Probe", "--method", "add",
            "--output", executable.toString());
        assertEquals(0, build.exit(), build.stderr());
        assertTrue(Files.isRegularFile(executable));
        var binaryOutput = command(List.of(executable.toString(), "20", "22", "2147483647", "1"), space, true);
        assertEquals(0, binaryOutput.exit(), binaryOutput.stderr());
        assertEquals(List.of("42", "-2147483648"), binaryOutput.stdout().lines().toList());

        var invalidStandalone = command(List.of(executable.toString(), "2147483648", "1"), space, true);
        assertNotEquals(0, invalidStandalone.exit());
        assertTrue(invalidStandalone.stdout().isBlank(), invalidStandalone.stdout());
        byte[] original = Files.readAllBytes(executable);
        var refusedBuild = cli("build", "--source", source.toString(), "--class", "Probe", "--method", "add",
            "--output", executable.toString());
        assertNotEquals(0, refusedBuild.exit());
        assertArrayEquals(original, Files.readAllBytes(executable), "A failed build must not modify an existing binary");

        var rejected = cli("export", "--source", source.toString(), "--class", "Probe", "--output", out.toString());
        assertNotEquals(0, rejected.exit());
        assertEquals(JavaToBlood.translate(source, "Probe"), Files.readString(out), "Existing output must not be clobbered");
    }

    @Test
    void invalidInputsAndWrongToolchainCannotReturnAResult() throws Exception {
        Path source = Files.writeString(temp.resolve("Probe.java"),
            "public class Probe { public static int echo(int value) { return value; } }");
        var unknown = cli("run", "--source", source.toString(), "--class", "Probe", "--method", "missing");
        assertNotEquals(0, unknown.exit());
        assertTrue(unknown.stdout().isBlank(), unknown.stdout());
        assertFalse(unknown.stderr().isBlank(), "A failed call must explain the error");
        var wrongCompiler = cli("run", "--source", source.toString(), "--class", "Probe", "--method", "echo",
            "--blood", javaExecutable().toString(), "--arg", "42");
        assertNotEquals(0, wrongCompiler.exit());
        assertTrue(wrongCompiler.stdout().isBlank(), wrongCompiler.stdout());
        assertFalse(wrongCompiler.stderr().isBlank(), "A wrong compiler must explain the error");
        Path notWritten = temp.resolve("invalid.blood");
        var invalid = cli("export", "--source", source.toString(), "--class", "NoSuchClass",
            "--output", notWritten.toString());
        assertNotEquals(0, invalid.exit());
        assertFalse(Files.exists(notWritten), "A rejected translation must not emit a partial artifact");
    }

    private record Oracle(URLClassLoader loader, Class<?> type, JavaToBlood.Translation translation)
        implements AutoCloseable {
        @Override public void close() throws IOException { loader.close(); }
    }

    private Oracle oracle() throws Exception {
        Path fixture = JavaToBloodTest.copyOracle(temp.resolve("oracle source"));
        Path classes = Files.createDirectories(temp.resolve("oracle classes"));
        var java = ToolProvider.getSystemJavaCompiler();
        assertNotNull(java, "A full JDK is required for the independent Java oracle");
        assertEquals(0, java.run(null, null, null, "--release", "22", "-proc:none",
            "-d", classes.toString(), fixture.toString()));
        var translation = JavaToBlood.compile(fixture, JavaToBloodTest.CLASS);
        var loader = new URLClassLoader(new URL[] { classes.toUri().toURL() }, ClassLoader.getPlatformClassLoader());
        try {
            return new Oracle(loader, loader.loadClass(JavaToBloodTest.CLASS), translation);
        } catch (Exception | Error failure) {
            loader.close();
            throw failure;
        }
    }

    private static void verify(Oracle oracle, String method, List<Object[]> vectors) throws Exception {
        var declaration = oracle.translation().methods().stream()
            .filter(item -> item.name().equals(method)).findFirst().orElseThrow();
        var signature = declaration.parameters().stream().map(NativeDifferentialTest::primitive)
            .toArray(Class<?>[]::new);
        var jvm = oracle.type().getMethod(method, signature);
        assertEquals(primitive(declaration.result()), jvm.getReturnType());
        var encoded = vectors.stream().map(vector -> Arrays.stream(vector).map(Object::toString).toList()).toList();
        try (var nativeKernel = new NativeRunner(null).compile(oracle.translation(), method)) {
            var actual = nativeKernel.runBatch(encoded);
            assertEquals(vectors.size(), actual.size(), "Each row must produce exactly one result for " + method);
            for (int i = 0; i < vectors.size(); i++) {
                String expected = jvm.invoke(null, vectors.get(i)).toString();
                final int index = i;
                assertEquals(expected, actual.get(i),
                    () -> method + " row " + index + " " + encoded.get(index) + " with seed 0x" + Long.toHexString(SEED));
            }
            System.out.println("Java/Blood parity: " + method + " matched " + vectors.size() + " vectors");
        }
    }

    private record Outcome(int exit, String stdout, String stderr) {}

    private Outcome cli(String... arguments) throws Exception {
        Path cp = Path.of(ReverseCli.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var argv = new ArrayList<>(List.of(javaExecutable().toString(), "--enable-native-access=ALL-UNNAMED", "-cp", cp.toString(), ReverseCli.class.getName()));
        argv.addAll(List.of(arguments));
        return command(argv, temp);
    }

    private Outcome command(List<String> argv, Path directory) throws Exception {
        return command(argv, directory, false);
    }

    private Outcome command(List<String> argv, Path directory, boolean withoutJava) throws Exception {
        Path stdout = Files.createTempFile(temp, "stdout-", ".log");
        Path stderr = Files.createTempFile(temp, "stderr-", ".log");
        var child = new ProcessBuilder(argv).directory(directory.toFile()).redirectOutput(stdout.toFile())
            .redirectError(stderr.toFile());
        if (withoutJava) {
            for (String key : List.of("JAVA_HOME", "JDK_HOME", "CLASSPATH", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS")) {
                child.environment().remove(key);
            }
            child.environment().put("PATH", isWindows()
                ? Path.of(child.environment().get("SystemRoot"), "System32").toString()
                : directory.toString());
        }
        if(isWindows()) {
            // The Windows test parent also uses the same safe containment, rather than
            // falling back to PID-tree termination on a test timeout. Its CLI child may
            // create its own nested private Job for the native compiler.
            Map<String,String> environment=new java.util.HashMap<>(child.environment());
            if(withoutJava){
                environment.keySet().removeIf(k->k.equalsIgnoreCase("PATH"));
                environment.put("PATH",Path.of(child.environment().get("SystemRoot"),"System32").toString());
                var keys=List.of("JAVA_HOME","JDK_HOME","CLASSPATH","JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS");
                environment.keySet().removeIf(k->keys.stream().anyMatch(k::equalsIgnoreCase));
            }
            var result=WindowsJobProcess.run(argv,directory,environment,Duration.ofSeconds(90),256*1024);
            return new Outcome(result.exitCode(),result.stdout(),result.stderr());
        }
        Process process = child.start();
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), () -> "Process exceeded its test deadline: " + argv.getFirst());
            return new Outcome(process.exitValue(), Files.readString(stdout), Files.readString(stderr));
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static Path javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java");
    }

    private static boolean isWindows() { return System.getProperty("os.name").startsWith("Windows"); }

    private static Class<?> primitive(String name) {
        return switch (name) {
            case "int" -> int.class;
            case "long" -> long.class;
            case "boolean" -> boolean.class;
            default -> throw new AssertionError("Unexpected or missing ABI type " + name);
        };
    }
    private static Object[] row(Object... arguments) { return arguments; }
}
