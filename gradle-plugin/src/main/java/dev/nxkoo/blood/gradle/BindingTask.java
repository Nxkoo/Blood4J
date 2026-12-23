package dev.nxkoo.blood.gradle;

import dev.nxkoo.blood.bindgen.Abi;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.*;

import javax.inject.Inject;
import java.io.IOException;
import java.nio.file.Path;

@org.gradle.work.DisableCachingByDefault(because = "Each output type defines its own cache policy")
public abstract class BindingTask extends DefaultTask {
    @Input public abstract Property<String> getModuleName();
    @InputDirectory @PathSensitive(PathSensitivity.RELATIVE) public abstract DirectoryProperty getArtifacts();
    @OutputDirectory public abstract DirectoryProperty getDestination();
    @Inject protected abstract FileSystemOperations getFiles();

    final Path input() { return getArtifacts().get().getAsFile().toPath(); }
    final Abi readAbi() throws IOException {
        var abi = Abi.read(input().resolve("linux-x86_64.json"));
        if (java.nio.file.Files.exists(input().resolve("windows-x86_64.json"))) {
            var windows = Abi.read(input().resolve("windows-x86_64.json"));
            if (!abi.equals(windows)) throw new IOException("Inconsistent cross-platform ABI for " + getModuleName().get());
            windows.verifyWindows(input().resolve("windows-x86_64/exports.txt"));
        }
        return abi;
    }
    final Path resetOutput() {
        var dir = getDestination().get().getAsFile().toPath();
        getFiles().delete(s -> s.delete(dir));
        return dir;
    }
}
