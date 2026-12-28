package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AotCacheTest {
    private static final String PIN = "a".repeat(64);
    private static final String SELECTED = "b".repeat(64);
    private static final JavaToBlood.Method METHOD = new JavaToBlood.Method("add", "j2b_add", "int", List.of("int"));
    @TempDir Path temp;

    @Test void keyBindsSourceManifestAbiBuildCompilerAndEnvironmentWithoutStoringSecrets() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("cache"));
        var cache = AotCache.open(dir, PIN);
        var environment = new LinkedHashMap<String, String>();
        environment.put("PATH", "/trusted/compiler");
        environment.put("SECRET", "not-stored-raw");
        var reverseOrder = new LinkedHashMap<String, String>();
        reverseOrder.put("SECRET", "not-stored-raw");
        reverseOrder.put("PATH", "/trusted/compiler");
        byte[] compilerHash = new byte[32];
        String key = key(cache, "generated scalar-v1", "manifest", METHOD, "release", compilerHash,
            "blood 0.0.23 (#abc)", "", environment);
        assertTrue(key.matches("[0-9a-f]{64}"));
        assertEquals(key, key(cache, "generated scalar-v1", "manifest", METHOD, "release", compilerHash,
            "blood 0.0.23 (#abc)", "", reverseOrder));
        assertNotEquals(key, key(cache, "generated read-only-bytes-v1", "manifest", METHOD, "release", compilerHash,
            "blood 0.0.23 (#abc)", "", environment));
        assertNotEquals(key, key(cache, "generated scalar-v1", "manifest changed", METHOD, "release", compilerHash,
            "blood 0.0.23 (#abc)", "", environment));
        assertNotEquals(key, key(cache, "generated scalar-v1", "manifest", new JavaToBlood.Method(
            "add", "j2b_add", "long", List.of("long")), "release", compilerHash, "blood 0.0.23 (#abc)", "", environment));
        assertNotEquals(key, key(cache, "generated scalar-v1", "manifest", METHOD, "debug", compilerHash,
            "blood 0.0.23 (#abc)", "", environment));
        assertNotEquals(key, key(cache, "generated scalar-v1", "manifest", METHOD, "release", compilerHash,
            "blood 0.0.23 (#def)", "", environment));
        assertNotEquals(key, key(cache, "generated scalar-v1", "manifest", METHOD, "release", compilerHash,
            "blood 0.0.23 (#abc)", "different compiler stderr", environment));
        byte[] otherCompiler = compilerHash.clone();
        otherCompiler[0] = 1;
        assertNotEquals(key, key(cache, "generated scalar-v1", "manifest", METHOD, "release", otherCompiler,
            "blood 0.0.23 (#abc)", "", environment));
        assertNotEquals(key, key(cache, "generated scalar-v1", "manifest", METHOD, "release", compilerHash,
            "blood 0.0.23 (#abc)", "", Map.of("PATH", "/trusted/compiler", "SECRET", "changed")));
        assertNotEquals(key, key(AotCache.open(dir, "c".repeat(64)), "generated scalar-v1", "manifest",
            METHOD, "release", compilerHash, "blood 0.0.23 (#abc)", "", environment));
        try (var files = Files.list(dir)) {
            assertEquals(0, files.count(), "Identity lookup must not serialize environment or other input fields");
        }
    }

    @Test void publishedContainerRestoresExactBytesAndCorruptionRefusesWithoutWritingOutput() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("cache"));
        var cache = AotCache.open(dir, PIN);
        Path binary = Files.write(temp.resolve("compiled"), new byte[] {'M', 'Z', 0, 1, 2, 3});
        Path output = temp.resolve("restored");
        assertFalse(cache.restore(SELECTED, output));
        assertFalse(Files.exists(output));
        assertEquals(binary, cache.publish(SELECTED, binary));
        assertTrue(cache.restore(SELECTED, output));
        assertArrayEquals(Files.readAllBytes(binary), Files.readAllBytes(output));
        if (Files.getFileAttributeView(output, PosixFileAttributeView.class) != null) {
            assertTrue(Files.isExecutable(output));
        }

        Path entry = dir.resolve(SELECTED + ".b4j").resolve("artifact.bin");
        byte[] damaged = Files.readAllBytes(entry);
        damaged[damaged.length - 1] ^= 1;
        Files.write(entry, damaged);
        Path rejected = temp.resolve("rejected");
        assertThrows(IOException.class, () -> cache.restore(SELECTED, rejected));
        assertFalse(Files.exists(rejected));
        assertArrayEquals(damaged, Files.readAllBytes(entry), "Corrupt entries are not overwritten or removed");
        assertThrows(IOException.class, () -> cache.publish(SELECTED, binary));
        assertArrayEquals(damaged, Files.readAllBytes(entry));
    }

    @Test void twoIndependentProcessesPublishExactlyOneWinnerAndBothReceiveItsBytes() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("cache"));
        Path a = Files.write(Files.createDirectory(temp.resolve("p1")).resolve("native"), new byte[]{1,2,3,4,5});
        Path b = Files.write(Files.createDirectory(temp.resolve("p2")).resolve("native"), new byte[]{5,4,3,2,1});
        Path outputA = temp.resolve("result-a");
        Path outputB = temp.resolve("result-b");
        Process first = publisher(dir, a, outputA);
        Process second = publisher(dir, b, outputB);
        try {
            assertTrue(first.waitFor(30, TimeUnit.SECONDS), "First publisher deadline");
            assertTrue(second.waitFor(30, TimeUnit.SECONDS), "Second publisher deadline");
            assertEquals(0, first.exitValue(), Files.readString(temp.resolve("result-a.log")));
            assertEquals(0, second.exitValue(), Files.readString(temp.resolve("result-b.log")));
            assertArrayEquals(Files.readAllBytes(outputA), Files.readAllBytes(outputB));
            var cache = AotCache.open(dir, PIN);
            Path result = temp.resolve("restored");
            assertTrue(cache.restore(SELECTED, result));
            assertArrayEquals(Files.readAllBytes(outputA), Files.readAllBytes(result));
            assertTrue(Arrays.equals(Files.readAllBytes(result), Files.readAllBytes(a))
                || Arrays.equals(Files.readAllBytes(result), Files.readAllBytes(b)));
            try (var entries = Files.list(dir)) {
                assertEquals(Set.of(SELECTED + ".b4j", ".b4j-aot.lock"),
                    new java.util.HashSet<>(entries.map(e -> e.getFileName().toString()).toList()));
            }
        } finally {
            if (first.isAlive()) first.destroyForcibly();
            if (second.isAlive()) second.destroyForcibly();
        }
    }

    @Test void refusesMissingIdentityLinkedDirectoryAndUnexpectedFiles() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("cache"));
        assertThrows(IllegalArgumentException.class, () -> AotCache.open(dir, "label-not-hash"));
        assertThrows(IOException.class, () -> AotCache.open(temp.resolve("absent"), PIN));
        Path ordinary = Files.writeString(temp.resolve("file"), "not a directory");
        assertThrows(IOException.class, () -> AotCache.open(ordinary, PIN));
        // A POSIX link fixture needs no elevated privilege. On Windows, explicitly record
        // when this filesystem cannot create one; file replacement tests remain unconditional.
        Path link = temp.resolve("linked");
        try {
            Files.createSymbolicLink(link, dir);
        } catch (java.nio.file.FileSystemException | UnsupportedOperationException unavailable) {
            if (!System.getProperty("os.name").startsWith("Windows")) throw unavailable;
            System.out.println("Windows link fixture unavailable: " + unavailable.getClass().getSimpleName());
        }
        if (Files.isSymbolicLink(link)) assertThrows(IOException.class, () -> AotCache.open(link, PIN));
        var cache = AotCache.open(dir, PIN);
        Files.writeString(dir.resolve("unexpected"), "do not delete me");
        Path binary = Files.write(temp.resolve("compiled"), new byte[]{1,2,3,4});
        assertThrows(IOException.class, () -> cache.publish(SELECTED, binary));
        assertEquals("do not delete me", Files.readString(dir.resolve("unexpected")));

        var posix = Files.getFileAttributeView(dir, PosixFileAttributeView.class);
        if (posix != null) {
            var original = posix.readAttributes().permissions();
            var permissive = new java.util.HashSet<>(original);
            permissive.add(PosixFilePermission.GROUP_WRITE);
            try {
                posix.setPermissions(permissive);
                assertThrows(IOException.class, () -> AotCache.open(dir, PIN));
            } finally { posix.setPermissions(original); }
        }
    }

    @Test void incompleteReservationIsRefusedWithoutReplacingOrRemovingIt() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("cache"));
        var cache = AotCache.open(dir, PIN);
        Path reservation = Files.createDirectory(dir.resolve(SELECTED + ".b4j"));
        Path output = temp.resolve("output");
        assertThrows(IOException.class, () -> cache.restore(SELECTED, output));
        assertFalse(Files.exists(output));
        Path binary = Files.write(temp.resolve("compiled"), new byte[]{1,2,3,4});
        assertThrows(IOException.class, () -> cache.publish(SELECTED, binary));
        assertTrue(Files.isDirectory(reservation));
        try (var files = Files.list(reservation)) {
            assertEquals(0, files.count());
        }
    }

    @Test void fullCacheDoesNotPublishOrEvictExistingEntries() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("cache"));
        var cache = AotCache.open(dir, PIN);
        for (int i=0; i<256; i++) Files.write(Files.createDirectory(dir.resolve("%064x.b4j".formatted(i))).resolve("artifact.bin"), new byte[]{1});
        var binary = Files.write(temp.resolve("compiled"), new byte[]{1,2,3,4});
        assertThrows(IOException.class, () -> cache.publish(SELECTED, binary));
        assertFalse(Files.exists(dir.resolve(SELECTED + ".b4j")));
        try (var entries = Files.list(dir)) {
            assertEquals(256, entries.filter(e -> e.toString().endsWith(".b4j")).count());
        }
    }

    @Test void cliOnlyAcceptsAnExplicitPairedCacheForBuildAndRun() throws Exception {
        Path source = Files.writeString(temp.resolve("Probe.java"), "public class Probe { public static int id(int x) { return x; } }");
        var dir = Files.createDirectory(temp.resolve("cache"));
        String[] malformed = {"run", "--source", source.toString(), "--class", "Probe", "--method", "id", "--cache-dir", dir.toString(), "--arg", "2"};
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        assertEquals(2, ReverseCli.execute(malformed, new PrintStream(out), new PrintStream(err)));
        assertEquals("", out.toString());
        assertTrue(err.toString().contains("provided together"));
        assertThrows(IllegalArgumentException.class, () -> new NativeRunner(null, null, PIN));
    }

    private static String key(AotCache cache, String source, String manifest, JavaToBlood.Method method,
                              String mode, byte[] hash, String stdout, String stderr, Map<String,String> env) throws IOException {
        return cache.key(source, manifest, method, List.of(mode), Path.of("compiler"), hash, stdout, stderr, env);
    }

    private Process publisher(Path dir, Path source, Path output) throws Exception {
        var jdk = Path.of(System.getProperty("java.home"), "bin",
            System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        String cp = Path.of(AotCache.class.getProtectionDomain().getCodeSource().getLocation().toURI()) +
            java.io.File.pathSeparator + Path.of(CachePublisher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        return new ProcessBuilder(jdk.toString(), "-cp", cp, CachePublisher.class.getName(),
            dir.toString(), PIN, SELECTED, source.toString(), output.toString())
            .redirectErrorStream(true).redirectOutput(output.resolveSibling(output.getFileName()+".log").toFile()).start();
    }
}
