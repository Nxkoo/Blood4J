package dev.nxkoo.blood.gradle;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.GradleException;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.IOException;

@DisableCachingByDefault(because = "The native linker depends on the host SDK")
public abstract class CompileBlood extends BloodTask {
    @OutputDirectory public abstract DirectoryProperty getDestination();
    /** Execution width only: it does not affect the native output contract. */
    @Internal public abstract Property<Integer> getWindowsCompilerWorkers();
    @Inject protected abstract FileSystemOperations getFiles();

    public CompileBlood() { getWindowsCompilerWorkers().convention(1); }

    @TaskAction public void buildLibrary() throws IOException {
        int workers = getWindowsCompilerWorkers().get();
        if (workers < 1 || workers > 8) throw new GradleException("blood4j.windowsCompilerWorkers must be 1..8");
        var out = getDestination().get().getAsFile().toPath();
        getFiles().delete(spec -> spec.delete(out));
        compile(out, "build");
        if (getTargets().get().contains("windows-x86_64")) {
            run("pwsh", "-NoProfile", "-File", tool("link-windows.ps1").toString(),
                "-NativeDir", out.toString(), "-Module", module(), "-LlvmBin", getLlvmBin().get(),
                "-Workers", Integer.toString(workers));
        }
    }
}
