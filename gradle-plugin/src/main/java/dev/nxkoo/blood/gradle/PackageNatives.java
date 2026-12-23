package dev.nxkoo.blood.gradle;

import dev.nxkoo.blood.bindgen.BindingGenerator;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.tasks.*;
import org.gradle.work.DisableCachingByDefault;
import java.io.IOException;

@DisableCachingByDefault(because = "Native binaries stay local")
public abstract class PackageNatives extends BindingTask {
    @Input public abstract ListProperty<String> getTargets();

    @TaskAction public void assemble() throws IOException {
        var out = resetOutput();
        var abi = readAbi();
        String module = getModuleName().get();
        for (String target : getTargets().get()) {
            var path = target.equals("windows-x86_64") ? input().resolve(target).resolve(module + ".dll")
                : input().resolve("lib" + module + ".so");
            BindingGenerator.pack(abi, module, target, path, out);
        }
    }
}
