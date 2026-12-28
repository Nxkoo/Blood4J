package dev.nxkoo.blood.gradle;

import dev.nxkoo.blood.bindgen.Abi;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.*;

import java.io.IOException;
import java.nio.file.Files;

/** Verify every fresh raw ABI; expose only its deterministic signatures downstream. */
@CacheableTask
public abstract class ValidateBloodAbi extends DefaultTask {
    @Internal public abstract DirectoryProperty getArtifacts();
    @InputFiles @PathSensitive(PathSensitivity.RELATIVE) public abstract ConfigurableFileCollection getEvidenceFiles();
    @Input public abstract ListProperty<String> getTargets();
    @OutputFile public abstract RegularFileProperty getSnapshot();

    @TaskAction public void verify() throws IOException {
        var base = getArtifacts().get().getAsFile().toPath();
        var abi = Abi.read(base.resolve("linux-x86_64.json"));
        var windowsAst = base.resolve("windows-x86_64.json");
        var windowsExport = base.resolve("windows-x86_64/exports.txt");
        // An unexpected partial Windows ABI is also an error, even in a Linux-only prebuilt tree.
        if (getTargets().get().contains("windows-x86_64") || Files.exists(windowsAst) || Files.exists(windowsExport)) {
            var windows = Abi.read(windowsAst);
            if (!abi.equals(windows)) throw new IOException("Inconsistent cross-platform ABI");
            windows.verifyWindows(windowsExport);
        }
        AbiSnapshot.write(getSnapshot().get().getAsFile().toPath(), abi);
    }
}
