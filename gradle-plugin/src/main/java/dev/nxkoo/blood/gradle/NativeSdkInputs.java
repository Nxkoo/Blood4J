package dev.nxkoo.blood.gradle;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Local SDK inputs relevant to the linker's fixed Windows import-library list. */
final class NativeSdkInputs {
    private static final List<String> LIBS = List.of("msvcrt.lib", "ucrt.lib", "vcruntime.lib",
        "legacy_stdio_definitions.lib", "kernel32.lib", "synchronization.lib", "bcrypt.lib", "ws2_32.lib", "oldnames.lib");

    private NativeSdkInputs() {}

    static List<File> windows(String libraryPath, String tools, String programFiles, String vsInstall) {
        Set<File> paths = new LinkedHashSet<>();
        for (String entry : libraryPath.split(";")) {
            String folder = entry.strip();
            if (folder.length() >= 2 && folder.startsWith("\"") && folder.endsWith("\"")) folder = folder.substring(1, folder.length() - 1);
            if (!folder.isBlank()) {
                try { libs(paths, Path.of(folder)); }
                catch (InvalidPathException malformed) { /* Not an effective library directory. */ }
            }
        }
        if (!tools.isBlank()) libs(paths, Path.of(tools, "lib", "x64"));
        if (!vsInstall.isBlank()) {
            Path vs = Path.of(vsInstall);
            include(paths, vs.resolve("VC/Auxiliary/Build/Microsoft.VCToolsVersion.default.txt"));
            include(paths, vs.resolve("VC/Auxiliary/Build/vcvarsall.bat"));
            include(paths, vs.resolve("Common7/Tools/Launch-VsDevShell.ps1"));
            include(paths, vs.resolve("Common7/Tools/VsDevCmd.bat"));
            for (Path version : versions(vs.resolve("VC/Tools/MSVC"))) libs(paths, version.resolve("lib/x64"));
        }
        if (!programFiles.isBlank()) {
            for (Path version : versions(Path.of(programFiles, "Windows Kits", "10", "Lib"))) {
                libs(paths, version.resolve("ucrt/x64"));
                libs(paths, version.resolve("um/x64"));
            }
        }
        var ordered = new ArrayList<>(paths);
        ordered.sort(Comparator.comparing(File::getAbsolutePath));
        return List.copyOf(ordered);
    }

    private static List<Path> versions(Path root) {
        File[] list = root.toFile().listFiles(File::isDirectory);
        if (list == null) return List.of();
        return Arrays.stream(list).map(File::toPath).sorted().toList();
    }

    private static void libs(Set<File> paths, Path root) {
        for (String name : LIBS) include(paths, root.resolve(name));
    }

    private static void include(Set<File> paths, Path file) {
        if (Files.isRegularFile(file)) paths.add(file.toAbsolutePath().normalize().toFile());
    }
}
