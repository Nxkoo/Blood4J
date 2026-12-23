package dev.nxkoo.blood.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;
import java.io.IOException;
import java.nio.file.Files;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

@DisableCachingByDefault(because = "Creates editable sources once")
public abstract class InitBlood extends BloodTask {
    @TaskAction public void create() throws IOException {
        var root = getSourceDirectory().get().getAsFile().toPath();
        var manifest = root.resolve("package.blood");
        var source = root.resolve("src/math.blood");
        if (Files.exists(manifest) || Files.exists(source))
            throw new GradleException("Blood package already exists at " + root + ". No files were changed.");
        String module = module();
        Files.createDirectories(source.getParent());
        Files.writeString(manifest, """
            Package {
                name: "%s"
                src: "src"
                caps: []
                ffi: Ffi { symbols: ["add"] }
            }
            """.formatted(module), CREATE_NEW);
        Files.writeString(source, """
            namespace %s;

            @export("add")
            pub fn add(a: i32, b: i32) -> i32 { a + b }

            test "addition" { assert add(20, 22) == 42 }
            """.formatted(module), CREATE_NEW);
    }
}
