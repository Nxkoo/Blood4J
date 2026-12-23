package dev.nxkoo.blood.gradle;

import dev.nxkoo.blood.bindgen.BindingGenerator;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.*;
import java.io.IOException;
import java.nio.file.Files;

@CacheableTask
public abstract class GenerateBindings extends BindingTask {
    @Input public abstract Property<String> getPackageName();
    @Input public abstract Property<String> getClassName();

    @TaskAction public void generate() throws IOException {
        var out = resetOutput();
        String pkg = getPackageName().get();
        String type = getClassName().get();
        String code = BindingGenerator.source(readAbi(), getModuleName().get(), pkg, type);
        var dir = Files.createDirectories(out.resolve(pkg.replace('.', '/')));
        Files.writeString(dir.resolve(type + ".java"), code);
    }
}
