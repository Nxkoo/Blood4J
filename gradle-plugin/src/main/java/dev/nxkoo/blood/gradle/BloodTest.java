package dev.nxkoo.blood.gradle;

import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;
import java.io.IOException;

@DisableCachingByDefault(because = "Runs package tests in the installed Blood compiler")
public abstract class BloodTest extends BloodTask {
    @TaskAction public void runTests() throws IOException {
        compile(getTemporaryDir().toPath().resolve("tests"), "test");
    }
}
