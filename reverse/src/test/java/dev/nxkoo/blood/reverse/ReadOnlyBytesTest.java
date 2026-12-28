package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ReadOnlyBytesTest {
    private static final String CLASS = "qa.reversefixture.ByteKernel";
    private static final JavaToBlood.Profile BYTES = JavaToBlood.Profile.READ_ONLY_BYTES_V1;
    @TempDir Path temp;

    @Test
    void binaryAccessIsOptInAndCarriesAnExplicitByteArraySignature() throws Exception {
        Path source = fixture();
        assertThrows(IllegalArgumentException.class, () -> JavaToBlood.translate(source, CLASS));
        var translation = JavaToBlood.compile(source, CLASS, BYTES);
        assertEquals(translation.source(), JavaToBlood.translate(source, CLASS, BYTES));
        var fingerprint = translation.methods().stream()
            .filter(method -> method.name().equals("fingerprint")).findFirst().orElseThrow();
        assertEquals(List.of("byte[]", "int"), fingerprint.parameters());
        assertEquals("long", fingerprint.result());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unsupported")
    void rejectIndexingOutsideTheProvenReadOnlyLoop(String caseName, String source) throws IOException {
        Path file = Files.writeString(temp.resolve("Bad.java"), source);
        var error = assertThrows(IllegalArgumentException.class, () -> JavaToBlood.translate(file, "Bad", BYTES), caseName);
        assertNotNull(error.getMessage());
        assertFalse(error.getMessage().isBlank());
    }

    static Stream<Arguments> unsupported() {
        return Stream.of(
            Arguments.of("unbounded random access",
                "public class Bad { public static int run(byte[] a, int n) { return a[n]; } }"),
            Arguments.of("different array bounds",
                "public class Bad { public static int run(byte[] a, byte[] b) { int s=0; for(int i=0;i<b.length;i++) s+=a[i]; return s; } }"),
            Arguments.of("index expression",
                "public class Bad { public static int run(byte[] a) { int s=0; for(int i=0;i<a.length;i++) s+=a[i+1]; return s; } }"),
            Arguments.of("bad loop initializer",
                "public class Bad { public static int run(byte[] a) { int s=0; for(int i=-1;i<a.length;i++) s+=a[i]; return s; } }"),
            Arguments.of("mutated induction variable",
                "public class Bad { public static int run(byte[] a) { int s=0; for(int i=0;i<a.length;i++){i=i+1; s+=a[i];} return s; } }"),
            Arguments.of("byte write",
                "public class Bad { public static int run(byte[] a) { for(int i=0;i<a.length;i++) a[i]=1; return a.length; } }"),
            Arguments.of("parameter replacement",
                "public class Bad { public static int run(byte[] a, byte[] b) { a=b; return a.length; } }"),
            Arguments.of("null/reference logic",
                "public class Bad { public static int run(byte[] a) { return a==null ? 0 : a.length; } }"),
            Arguments.of("array allocation",
                "public class Bad { public static int run(byte[] a) { return new byte[a.length].length; } }")
        );
    }

    @Test
    @Tag("native")
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void realNativeByteFilesMatchRegularJavaWithBoundariesAndExactSignedValues() throws Exception {
        Path source = fixture();
        Path classes = Files.createDirectory(temp.resolve("oracle"));
        var java = ToolProvider.getSystemJavaCompiler();
        assertNotNull(java);
        assertEquals(0, java.run(null, null, null, "--release", "22", "-proc:none",
            "-d", classes.toString(), source.toString()));
        var translation = JavaToBlood.compile(source, CLASS, BYTES);
        var bufferDir = Files.createDirectory(temp.resolve("binary files with spaces"));
        var buffers = new ArrayList<byte[]>();
        buffers.add(new byte[0]);
        buffers.add(new byte[] {-128, -127, -1, 0, 1, 7, 8, 127});
        buffers.add(new byte[] {-1, 1, 2});
        buffers.add(new byte[] {1, 2, -1});
        byte[] allValues = new byte[256];
        for (int i=0; i<allValues.length; i++) allValues[i]=(byte)i;
        buffers.add(allValues);
        var random = new SplittableRandom(0xB100D4003L);
        for (int i=0; i<129; i++) {
            int size = i == 128 ? 65_537 : random.nextInt(1025);
            var values = new byte[size];
            random.nextBytes(values);
            buffers.add(values);
        }
        var paths = new ArrayList<String>();
        for (int i=0; i<buffers.size(); i++) {
            paths.add("@" + Files.write(bufferDir.resolve("sample "+i+".bin"), buffers.get(i)));
        }

        var runner = new NativeRunner(null);
        try (var loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
             var sum = runner.compile(translation, "signedSum");
             var until = runner.compile(translation, "untilMinusOne");
             var fingerprint = runner.compile(translation, "fingerprint");
             var both = runner.compile(translation, "both")) {
            var oracle = loader.loadClass(CLASS);
            var sumMethod = oracle.getMethod("signedSum", byte[].class);
            var untilMethod = oracle.getMethod("untilMinusOne", byte[].class);
            var fingerprintMethod = oracle.getMethod("fingerprint", byte[].class, int.class);
            var bothMethod = oracle.getMethod("both", byte[].class, byte[].class);
            var singleRows = paths.stream().map(List::of).toList();
            var pairRows = new ArrayList<List<String>>();
            var fingerprintRows = new ArrayList<List<String>>();
            var seeds = new int[buffers.size()];
            for (int i=0; i<buffers.size(); i++) {
                seeds[i] = i == 0 ? Integer.MIN_VALUE : random.nextInt();
                fingerprintRows.add(List.of(paths.get(i), Integer.toString(seeds[i])));
                pairRows.add(List.of(paths.get(i), paths.get(paths.size()-1-i)));
            }
            assertThrows(IllegalArgumentException.class, () -> sum.run(List.of("not-an-at-file")));
            assertThrows(IOException.class, () -> sum.run(List.of("@" + bufferDir.resolve("missing.bin"))));
            assertThrows(IOException.class, () -> sum.run(List.of("@" + bufferDir)));
            Path oversize = Files.createTempFile(temp, "over-limit-", ".bin");
            try (var large = new java.io.RandomAccessFile(oversize.toFile(), "rw")) {
                large.setLength(64L * 1024 * 1024 + 1);
            }
            assertThrows(IOException.class, () -> sum.run(List.of("@" + oversize)));

            var sums = sum.runBatch(singleRows);
            var stops = until.runBatch(singleRows);
            var fingerprints = fingerprint.runBatch(fingerprintRows);
            var pairs = both.runBatch(pairRows);
            for (var results : List.of(sums, stops, fingerprints, pairs)) {
                assertEquals(buffers.size(), results.size());
            }
            for (int i=0; i<buffers.size(); i++) {
                byte[] bytes = buffers.get(i);
                String label = "buffer "+i+" length "+bytes.length;
                assertEquals(sumMethod.invoke(null, (Object) bytes).toString(), sums.get(i), label);
                assertEquals(untilMethod.invoke(null, (Object) bytes).toString(), stops.get(i), label);
                assertEquals(fingerprintMethod.invoke(null, bytes, seeds[i]).toString(), fingerprints.get(i), label);
                assertEquals(bothMethod.invoke(null, bytes, buffers.get(buffers.size()-1-i)).toString(), pairs.get(i), label);
            }
            System.out.println("Java/Blood parity: "+(buffers.size()*4)+" binary invocations, including empty, all 256 byte values, and 65,537 bytes");
        }
    }

    private Path fixture() throws IOException {
        try (var stream = ReadOnlyBytesTest.class.getResourceAsStream("/reverse/ByteKernel.java")) {
            assertNotNull(stream);
            Path path = temp.resolve("ByteKernel.java");
            Files.copy(stream, path);
            return path;
        }
    }
}
