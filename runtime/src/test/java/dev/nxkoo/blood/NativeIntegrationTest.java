package dev.nxkoo.blood;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class NativeIntegrationTest {
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"recovery", "missing", "lifecycle", "concurrency", "hotScopes"})
    void nativeContract(String scenario) throws Exception {
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        Path nativeDir = Path.of(System.getProperty("blood4j.nativeDir"));
        Path library = nativeDir.resolve(windows ? "windows-x86_64/mathops.dll" : "linux-x86_64/libmathops.so");
        assertTrue(Files.isRegularFile(library), "Build the Blood fixture first. See README.md. Missing " + library);
        String override = System.getProperty("blood4j.probeJavaHome");
        Path java = Path.of(override == null ? System.getProperty("java.home") : override,
            "bin", windows ? "java.exe" : "java");
        Path logDir = Files.createDirectories(library.getParent().resolve(override == null ? "logs" : "logs-override"));
        Path log = logDir.resolve(scenario + ".log");
        Process child = new ProcessBuilder(java.toString(), "--enable-native-access=ALL-UNNAMED",
            "-XX:ErrorFile=" + logDir.resolve("hs_err_pid%p.log"),
            "-cp", System.getProperty("blood4j.probeClasspath"), NativeProbe.class.getName(),
            library.toString(), scenario)
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            if (!child.waitFor(45, TimeUnit.SECONDS)) fail("Native probe timed out. See " + log);
            String output = Files.readString(log);
            assertEquals(0, child.exitValue(), output);
            assertTrue(output.contains("PASS " + scenario + " "), output);
            System.out.print(output);
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }
}
