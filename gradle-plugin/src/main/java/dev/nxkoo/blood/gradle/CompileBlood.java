package dev.nxkoo.blood.gradle;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.IOException;

@DisableCachingByDefault(because = "The native linker depends on the host SDK")
public abstract class CompileBlood extends BloodTask {
    @OutputDirectory public abstract DirectoryProperty getDestination();
    @Inject protected abstract FileSystemOperations getFiles();

    @TaskAction public void buildLibrary() throws IOException {
        var out = getDestination().get().getAsFile().toPath();
        getFiles().delete(spec -> spec.delete(out));
        compile(out, "build");
        if (getTargets().get().contains("windows-x86_64")) {
            run("pwsh", "-NoProfile", "-File", tool("link-windows.ps1").toString(),
                "-NativeDir", out.toString(), "-Module", module(), "-LlvmBin", getLlvmBin().get());
        }
    }
}
