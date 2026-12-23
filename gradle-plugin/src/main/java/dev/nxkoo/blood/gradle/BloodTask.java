package dev.nxkoo.blood.gradle;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.process.ExecOperations;

import javax.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@org.gradle.work.DisableCachingByDefault(because = "Native tooling depends on the host environment")
public abstract class BloodTask extends DefaultTask {
    @Inject protected abstract ExecOperations getExec();
    @Internal public abstract DirectoryProperty getSourceDirectory();
    @Input public abstract Property<String> getModuleName();
    @Input public abstract ListProperty<String> getTargets();
    @Input public abstract Property<String> getBloodExecutable();
    @Input public abstract Property<String> getClangExecutable();
    @Input public abstract Property<String> getDockerImage();
    @Input public abstract Property<String> getLlvmBin();

    final void configureFrom(BloodExtension ext) {
        getSourceDirectory().set(ext.getSourceDirectory());
        getModuleName().set(ext.getModuleName());
        getTargets().set(ext.getTargets());
        getBloodExecutable().set(ext.getBloodExecutable());
        getClangExecutable().set(ext.getClangExecutable());
        getDockerImage().set(ext.getDockerImage());
        getLlvmBin().set(ext.getLlvmBin());
    }

    final String module() {
        String name = getModuleName().get();
        if (!name.matches("[a-z][a-z0-9_]*")) throw new GradleException("Invalid blood4j.moduleName: " + name);
        return name;
    }

    final void validateTargets() {
        var targets = getTargets().get();
        if (targets.isEmpty() || !Set.of("windows-x86_64", "linux-x86_64").containsAll(targets))
            throw new GradleException("Choose linux-x86_64 or windows-x86_64. Requested: " + targets);
        if (targets.contains("windows-x86_64") && !System.getProperty("os.name").startsWith("Windows"))
            throw new GradleException("Link windows-x86_64 on a Windows host with the Windows SDK.");
    }

    final Path tool(String resource) throws IOException {
        Path path = getTemporaryDir().toPath().resolve(resource);
        try (var stream = BloodTask.class.getResourceAsStream(resource)) {
            if (stream == null) throw new IOException("Missing Blood4J tool " + resource);
            Files.copy(stream, path, StandardCopyOption.REPLACE_EXISTING);
        }
        return path;
    }

    final void run(String... command) {
        getExec().exec(spec -> spec.commandLine((Object[]) command));
    }

    final void compile(Path out, String action) throws IOException {
        validateTargets();
        Files.createDirectories(out);
        Path source = getSourceDirectory().get().getAsFile().toPath();
        Path script = tool("compile.sh");
        String targets = String.join(",", getTargets().get());
        String image = getDockerImage().get();
        if (image.isBlank()) {
            run("bash", script.toString(), source.toString(), out.toString(), module(), action,
                targets, getBloodExecutable().get(), getClangExecutable().get());
        } else {
            var command = new ArrayList<>(List.of(
                "docker", "run", "--rm", "--pull", "never", "--network", "none", "--tmpfs", "/tmp:exec,size=2g",
                "--mount", "type=bind,src=" + source + ",dst=/src,readonly",
                "--mount", "type=bind,src=" + script.getParent() + ",dst=/tools,readonly"));
            boolean test = action.equals("test");
            if (!test) command.addAll(List.of("--mount", "type=bind,src=" + out + ",dst=/out"));
            command.addAll(List.of(image, "bash", "/tools/compile.sh", "/src", test ? "/tmp/out" : "/out",
                module(), action, targets, getBloodExecutable().get(), getClangExecutable().get()));
            run(command.toArray(String[]::new));
        }
    }
}
