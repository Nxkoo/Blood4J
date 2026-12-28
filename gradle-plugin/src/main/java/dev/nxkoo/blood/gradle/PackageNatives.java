package dev.nxkoo.blood.gradle;

import dev.nxkoo.blood.bindgen.BindingGenerator;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.*;
import org.gradle.work.DisableCachingByDefault;
import java.io.IOException;
import java.nio.file.Files;

@DisableCachingByDefault(because = "Native binaries stay local")
public abstract class PackageNatives extends BindingTask {
    @Input public abstract ListProperty<String> getTargets();
    // Local-only task: retain distinct target paths, including both toolchain.txt records.
    @InputFiles @PathSensitive(PathSensitivity.ABSOLUTE) public abstract ConfigurableFileCollection getNativeInputs();

    @TaskAction public void assemble() throws IOException {
        var out = resetOutput();
        var abi = readAbi();
        String module = getModuleName().get();
        var licenses = Files.createDirectories(out.resolve("META-INF/licenses"));
        try (var license = PackageNatives.class.getResourceAsStream("blood-LICENSE.txt")) {
            if (license == null) throw new IOException("Missing Blood license");
            Files.copy(license, licenses.resolve("blood-LICENSE.txt"));
        }
        for (String target : getTargets().get()) {
            var path = target.equals("windows-x86_64") ? input().resolve(target).resolve(module + ".dll")
                : input().resolve("lib" + module + ".so");
            BindingGenerator.pack(abi, module, target, path, out, input().resolve(target).resolve("toolchain.txt"));
        }
    }
}
