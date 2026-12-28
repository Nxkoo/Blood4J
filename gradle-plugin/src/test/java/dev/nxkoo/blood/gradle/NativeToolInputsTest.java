package dev.nxkoo.blood.gradle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NativeToolInputsTest {
    @TempDir Path temp;

    private Path file(String path) throws IOException {
        Path output = temp.resolve(path);
        Files.createDirectories(output.getParent());
        return Files.writeString(output, "fixture");
    }

    @Test void actualToolPathFollowsSearchOrderAndExplicitPath() throws IOException {
        Path first = file("first/clang.exe");
        Path fallback = file("fallback/clang.exe");
        Path linker = file("fallback/lld-link.exe");
        String search = first.getParent() + File.pathSeparator + fallback.getParent();
        assertEquals(List.of(first.toFile(), linker.toFile()), BloodPlugin.nativeExecutables(
            List.of("clang.exe", "lld-link.exe"), search, temp.toFile(), true));
        assertEquals(List.of(fallback.toFile()), BloodPlugin.nativeExecutables(
            List.of(fallback.toString()), search, temp.toFile(), true));
    }

    @Test void recordsConcreteWindowsSdkAndExplicitImportLibraries() throws IOException {
        Path msvc = file("vs/VC/Tools/MSVC/14.1/lib/x64/msvcrt.lib");
        Path selector = file("vs/VC/Auxiliary/Build/Microsoft.VCToolsVersion.default.txt");
        Path sdk = file("programs/Windows Kits/10/Lib/10.0.1/um/x64/kernel32.lib");
        Path explicit = file("override/legacy_stdio_definitions.lib");
        Path unrelated = file("programs/Windows Kits/10/Lib/10.0.1/um/x64/unrelated.lib");
        var found = NativeSdkInputs.windows(explicit.getParent().toString(), "", temp.resolve("programs").toString(), temp.resolve("vs").toString());
        assertTrue(found.containsAll(List.of(msvc.toFile(), selector.toFile(), sdk.toFile(), explicit.toFile())));
        assertFalse(found.contains(unrelated.toFile()));
        Path newSdk = file("programs/Windows Kits/10/Lib/10.0.2/ucrt/x64/ucrt.lib");
        assertTrue(NativeSdkInputs.windows(explicit.getParent().toString(), "", temp.resolve("programs").toString(), temp.resolve("vs").toString()).contains(newSdk.toFile()));
    }
}
