package dev.nxkoo.blood.gradle;

import dev.nxkoo.blood.bindgen.BindingGenerator;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.gradle.api.GradleException;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

@DisableCachingByDefault(because = "Inspects the current host")
public abstract class BloodDoctor extends BloodTask {
    @TaskAction public void inspect() {
        validateTargets();
        getLogger().lifecycle("Java {} | {} | {}", Runtime.version(),
            org.gradle.util.GradleVersion.current(), getTargets().get());
        try {
            String image = getDockerImage().get();
            if (!image.isBlank()) {
                checkCompiler("docker", "run", "--rm", "--pull", "never", "--network", "none",
                    image, getBloodExecutable().get(), "--version");
                run("docker", "run", "--rm", "--pull", "never", "--network", "none",
                    image, getClangExecutable().get(), "--version");
            } else {
                checkCompiler(getBloodExecutable().get(), "--version");
                run(getClangExecutable().get(), "--version");
            }
            if (getTargets().get().contains("windows-x86_64")) {
                String bin = getLlvmBin().get();
                String prefix = bin.isBlank() ? "" : bin + java.io.File.separator;
                run(prefix + "clang.exe", "--version");
                run(prefix + "lld-link.exe", "--version");
            }
        } catch (RuntimeException error) {
            throw new GradleException("Check the Blood 0.0.23 image or executable, Clang and BLOOD4J_LLVM_BIN. " +
                "Windows also requires the Visual Studio C++ workload and Windows SDK.", error);
        }
    }

    private void checkCompiler(String... command) {
        var output = new ByteArrayOutputStream();
        getExec().exec(spec -> {
            spec.commandLine((Object[]) command);
            spec.setStandardOutput(output);
        });
        String actual = output.toString(StandardCharsets.UTF_8).strip();
        if (!BindingGenerator.COMPILER_BANNER.equals(actual))
            throw new GradleException("Expected " + BindingGenerator.COMPILER_BANNER + "; found " + actual);
        getLogger().lifecycle("{}", actual);
    }
}
