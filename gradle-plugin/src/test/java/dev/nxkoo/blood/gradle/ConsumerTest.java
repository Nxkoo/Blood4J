package dev.nxkoo.blood.gradle;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ConsumerTest {
    @TempDir Path parent;
    private Path root;

    private GradleRunner gradle(String... tasks) {
        var args = new java.util.ArrayList<>(java.util.List.of(tasks));
        args.addAll(java.util.List.of("--configuration-cache", "--max-workers=1", "--console=plain"));
        if (Boolean.getBoolean("blood4j.testOffline")) args.add("--offline");
        return GradleRunner.create().withProjectDir(root.toFile()).withArguments(args).forwardOutput();
    }

    @Test void fromEmptyProjectToInstalledApplication() throws Exception {
        root = Files.createDirectory(parent.resolve("independent project"));
        String repository = System.getProperty("staging");
        String release = System.getProperty("release");
        Files.writeString(root.resolve("settings.gradle"), """
            pluginManagement { repositories { maven { url = uri('%s') }; mavenCentral() } }
            dependencyResolutionManagement { repositories { maven { url = uri('%s') }; mavenCentral() } }
            rootProject.name = 'sample'
            """.formatted(repository, repository));
        Files.writeString(root.resolve("build.gradle"), """
            plugins {
                id 'application'
                id 'dev.nxkoo.blood' version '%s'
            }
            application { mainClass = 'Sample' }
            tasks.withType(JavaCompile).configureEach { options.release = 22 }
            """.formatted(release));
        gradle("initBlood").build();
        Path source = root.resolve("src/main/blood/src/math.blood");
        String original = Files.readString(source);
        assertTrue(gradle("initBlood").buildAndFail().getOutput().contains("already exists"));
        assertEquals(original, Files.readString(source));
        Path main = Files.createDirectories(root.resolve("src/main/java")).resolve("Sample.java");
        String java = """
            public class Sample {
                public static void main(String[] args) {
                    int result = blood.Bindings.add(20, 22);
                    System.out.println("result=" + result);
                }
            }
            """;
        Files.writeString(main, java);
        var first = gradle("clean", "run", "installDist", "check", "--build-cache").build();
        assertTrue(first.getOutput().contains("result=42"));
        var cleanCache = gradle("clean", "run", "installDist", "--build-cache").build();
        assertTrue(cleanCache.getOutput().contains("result=42"));
        assertEquals(TaskOutcome.SUCCESS, cleanCache.task(":compileBlood").getOutcome());
        assertEquals(TaskOutcome.FROM_CACHE, cleanCache.task(":generateBloodBindings").getOutcome());
        gradle("run").build();
        BuildResult second = gradle("run").build();
        assertTrue(second.getOutput().contains("Reusing configuration cache"));
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":compileBlood").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":generateBloodBindings").getOutcome());
        Files.writeString(main, java.replace("20, 22", "30, 12"));
        assertEquals(TaskOutcome.UP_TO_DATE, gradle("run").build().task(":compileBlood").getOutcome());
        Path generated = root.resolve("build/generated/sources/blood4j/main/blood/Bindings.java");
        byte[] bindings = Files.readAllBytes(generated);
        Files.writeString(source, original.replace("-> i32 { a + b }", "-> i32 { a + b + 1 }"));
        var implementationEdit = gradle("run").build();
        assertTrue(implementationEdit.getOutput().contains("result=43"));
        assertEquals(TaskOutcome.SUCCESS, implementationEdit.task(":compileBlood").getOutcome());
        assertTrue(Set.of(TaskOutcome.SUCCESS, TaskOutcome.UP_TO_DATE).contains(implementationEdit.task(":validateBloodAbi").getOutcome()));
        assertEquals(TaskOutcome.UP_TO_DATE, implementationEdit.task(":generateBloodBindings").getOutcome());
        assertEquals(TaskOutcome.UP_TO_DATE, implementationEdit.task(":compileJava").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, implementationEdit.task(":packageBloodNatives").getOutcome());
        assertArrayEquals(bindings, Files.readAllBytes(generated));

        var rawAbi = root.resolve("build/blood4j/native/linux-x86_64.json");
        byte[] validAbi = Files.readAllBytes(rawAbi);
        Files.writeString(rawAbi, "{ malformed raw ABI");
        var rejected = gradle("generateBloodBindings", "-x", "compileBlood").buildAndFail();
        assertEquals(TaskOutcome.FAILED, rejected.task(":validateBloodAbi").getOutcome());
        Files.write(rawAbi, validAbi);
        Path dist = root.resolve("build/install/sample/lib");
        Path jar = dist.resolve("sample.jar");
        assertEquals("result=42", launch(dist, true).strip());
        assertTrue(launch(dist, false, "-Dos.arch=unknown").contains("Unsupported Blood platform"));
        assertTrue(launch(dist, false, "-Djava.io.tmpdir=" + jar).contains("Cannot extract"));
        String platform = System.getProperty("os.name").startsWith("Windows") ? "windows-x86_64" : "linux-x86_64";
        String prefix = "/META-INF/blood4j/sample/" + platform + "/";
        byte[] metadata;
        try (var zip = FileSystems.newFileSystem(jar, Map.of())) {
            var path = zip.getPath(prefix + "manifest.properties");
            metadata = Files.readAllBytes(path);
            Files.writeString(path, Files.readString(path).replace("format=1", "format=2"));
        }
        assertTrue(launch(dist, false).contains("Incompatible Blood format"));
        try (var zip = FileSystems.newFileSystem(jar, Map.of())) {
            var path = zip.getPath(prefix + "manifest.properties");
            String originalManifest = new String(metadata, StandardCharsets.UTF_8);
            assertTrue(originalManifest.contains("compiler=0.0.23-304e45c1"));
            Files.writeString(path, originalManifest.replace("0.0.23-304e45c1", "0.0.19-5e13f0cd"));
        }
        assertTrue(launch(dist, false).contains("Incompatible Blood compiler"));
        try (var zip = FileSystems.newFileSystem(jar, Map.of())) {
            Files.delete(zip.getPath(prefix + "manifest.properties"));
        }
        assertTrue(launch(dist, false).contains("Missing native resource"));
        try (var zip = FileSystems.newFileSystem(jar, Map.of())) {
            Files.write(zip.getPath(prefix + "manifest.properties"), metadata);
            boolean windows = System.getProperty("os.name").startsWith("Windows");
            String entry = windows ? "windows-x86_64/sample.dll" : "linux-x86_64/libsample.so";
            Files.write(zip.getPath("/META-INF/blood4j/sample/" + entry), new byte[]{1, 2, 3});
        }
        assertTrue(launch(dist, false).contains("SHA-256 mismatch"));

        Files.writeString(source, original.replace("-> i32 { a + b }", "-> i64 { a.to_i64() + b.to_i64() }"));
        var changed = gradle("compileJava").buildAndFail();
        assertEquals(TaskOutcome.FAILED, changed.task(":compileJava").getOutcome());
        assertTrue(Files.readString(generated).contains("long add("));
        Files.writeString(source, original.replace("add", "sum"));
        Path manifest = root.resolve("src/main/blood/package.blood");
        Files.writeString(manifest, Files.readString(manifest).replace("add", "sum"));
        gradle("generateBloodBindings").build();
        assertTrue(Files.readString(generated).contains("int sum("));
        assertFalse(Files.readString(generated).contains("int add("));
        Files.writeString(source, "namespace sample;\npub fn broken(\n");
        assertEquals(TaskOutcome.FAILED, gradle("compileJava").buildAndFail().task(":compileBlood").getOutcome());
    }

    private String launch(Path dist, boolean success, String... flags) throws Exception {
        Path log = parent.resolve("app.log");
        var command = new java.util.ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(java.util.List.of(flags));
        command.addAll(java.util.List.of("--enable-native-access=ALL-UNNAMED", "-cp", dist + java.io.File.separator + "*", "Sample"));
        var process = new ProcessBuilder(command)
            .directory(parent.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            String output = Files.readString(log);
            assertEquals(success, process.exitValue() == 0, output);
            return output;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
