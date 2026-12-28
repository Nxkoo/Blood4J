package dev.nxkoo.blood.reverse;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
@Timeout(value = 4, unit = TimeUnit.MINUTES)
class AotCacheNativeTest {
    private static final String PIN = "3".repeat(64); // Synthetic pin for this isolated test toolchain context.
    @TempDir Path temp;

    @Test void realNativeHitHasSameBinaryAndResultCliBuildUsesItAndChangedSourceMisses() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("trusted cache"));
        Path source = Files.writeString(temp.resolve("Probe.java"),
            "public class Probe { public static int add(int a, int b) { return a + b; } }");
        var runner = new NativeRunner(null, dir, PIN);
        var original = JavaToBlood.compile(source, "Probe");
        byte[] cold;
        try (var first = runner.compile(original, "add")) {
            assertFalse(first.cacheHit());
            assertEquals("42", first.run(List.of("20", "22")));
            cold = Files.readAllBytes(first.binary());
        }
        Path originalEntry;
        try (var files = Files.list(dir)) {
            originalEntry = files.filter(path -> path.toString().endsWith(".b4j")).findFirst().orElseThrow().resolve("artifact.bin");
        }
        try (var second = new NativeRunner(null, dir, PIN).compile(original, "add")) {
            assertTrue(second.cacheHit());
            assertArrayEquals(cold, Files.readAllBytes(second.binary()));
            assertEquals(List.of("42", "-2147483648"), second.runBatch(List.of(List.of("20", "22"), List.of("2147483647","1"))));
            assertFalse(second.binary().startsWith(dir), "Cache containers must never be executed in place");
        }
        Path built = temp.resolve(System.getProperty("os.name").startsWith("Windows") ? "cli-built.exe" : "cli-built");
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        assertEquals(0, ReverseCli.execute(new String[]{"build", "--source", source.toString(), "--class",
            "Probe", "--method", "add", "--output", built.toString(), "--cache-dir", dir.toString(),
            "--cache-toolchain-id", PIN}, new PrintStream(out), new PrintStream(err)), err.toString());
        assertArrayEquals(cold, Files.readAllBytes(built));

        Files.writeString(source, "public class Probe { public static int add(int a, int b) { return a + b + 1; } }");
        try (var changed = runner.compile(JavaToBlood.compile(source,"Probe"), "add")) {
            assertFalse(changed.cacheHit(), "A new generated program must never hit the old entry");
            assertEquals("43", changed.run(List.of("20","22")));
        }
        try (var files = Files.list(dir)) {
            assertEquals(2, files.filter(path -> path.toString().endsWith(".b4j")).count());
        }
        byte[] damaged = Files.readAllBytes(originalEntry);
        damaged[damaged.length - 1] ^= 1;
        Files.write(originalEntry, damaged);
        assertThrows(IOException.class, () -> runner.compile(original, "add"), "Corruption must not be executed or overwritten");
        assertArrayEquals(damaged, Files.readAllBytes(originalEntry));
        try (var files = Files.list(dir)) {
            assertEquals(2, files.filter(path -> path.toString().endsWith(".b4j")).count());
        }
    }
}
