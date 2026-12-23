package dev.nxkoo.blood.gradle;

import org.gradle.api.*;
import org.gradle.api.plugins.JavaApplication;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.testing.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class BloodPlugin implements Plugin<Project> {
    private static final String ACCESS = "--enable-native-access=ALL-UNNAMED";

    @Override public void apply(Project project) {
        project.getPluginManager().apply("java");
        var ext = project.getExtensions().create("blood4j", BloodExtension.class);
        var layout = project.getLayout();
        var env = project.getProviders();
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        ext.getSourceDirectory().convention(layout.getProjectDirectory().dir("src/main/blood"));
        ext.getModuleName().convention(project.getName().toLowerCase(Locale.ROOT).replace('-', '_'));
        ext.getPackageName().convention("blood");
        ext.getClassName().convention("Bindings");
        ext.getTargets().convention(List.of(windows ? "windows-x86_64" : "linux-x86_64"));
        ext.getDockerImage().convention(env.environmentVariable("BLOOD4J_IMAGE")
            .orElse(windows ? "blood4j-compiler:0.0.19" : ""));
        ext.getLlvmBin().convention(env.environmentVariable("BLOOD4J_LLVM_BIN")
            .orElse(env.gradleProperty("blood4j.llvmBin")).orElse(""));
        ext.getBloodExecutable().convention("blood");
        ext.getClangExecutable().convention("clang");

        project.getDependencies().add("implementation", "dev.nxkoo.blood:runtime:" + version());
        var tasks = project.getTasks();
        var build = layout.getBuildDirectory();
        var nativeBuild = tasks.register("compileBlood", CompileBlood.class, task -> {
            configure(task, ext, "Compile the Blood package and verify its ABI.");
            task.getDestination().set(build.dir("blood4j/native"));
            task.getInputs().dir(ext.getSourceDirectory()).withPropertyName("bloodSources")
                .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE);
        });
        tasks.register("initBlood", InitBlood.class, task -> configure(task, ext, "Create a new Blood package."));
        tasks.register("bloodDoctor", BloodDoctor.class, task -> configure(task, ext, "Inspect native build tools."));
        var tests = tasks.register("bloodTest", BloodTest.class, task -> {
            configure(task, ext, "Run Blood package tests.");
            task.getInputs().dir(ext.getSourceDirectory());
        });
        tasks.named("check").configure(task -> task.dependsOn(tests));
        var sources = tasks.register("generateBloodBindings", GenerateBindings.class, task -> {
            task.setGroup("blood4j");
            task.getModuleName().set(ext.getModuleName());
            task.getPackageName().set(ext.getPackageName());
            task.getClassName().set(ext.getClassName());
            task.getArtifacts().set(nativeBuild.flatMap(CompileBlood::getDestination));
            task.getDestination().set(build.dir("generated/sources/blood4j/main"));
        });
        var resources = tasks.register("packageBloodNatives", PackageNatives.class, task -> {
            task.setGroup("blood4j");
            task.getModuleName().set(ext.getModuleName());
            task.getTargets().set(ext.getTargets());
            task.getArtifacts().set(nativeBuild.flatMap(CompileBlood::getDestination));
            task.getDestination().set(build.dir("generated/resources/blood4j/main"));
        });
        var main = project.getExtensions().getByType(SourceSetContainer.class).getByName("main");
        main.getJava().srcDir(sources.flatMap(GenerateBindings::getDestination));
        main.getResources().srcDir(resources.flatMap(PackageNatives::getDestination));
        tasks.withType(Test.class).configureEach(task -> task.jvmArgs(ACCESS));
        tasks.withType(JavaExec.class).configureEach(task -> {
            if (!task.getName().equals("run") || !project.getPluginManager().hasPlugin("application")) task.jvmArgs(ACCESS);
        });
        project.getPluginManager().withPlugin("application", ignored -> {
            var app = project.getExtensions().getByType(JavaApplication.class);
            var flags = new ArrayList<String>();
            app.getApplicationDefaultJvmArgs().forEach(flags::add);
            if (!flags.contains(ACCESS)) flags.add(ACCESS);
            app.setApplicationDefaultJvmArgs(flags);
        });
    }

    private static void configure(BloodTask task, BloodExtension ext, String description) {
        task.configureFrom(ext);
        task.setGroup("blood4j");
        task.setDescription(description);
    }

    private static String version() {
        try (var in = BloodPlugin.class.getResourceAsStream("/blood4j.version")) {
            if (in == null) throw new GradleException("Missing Blood4J version resource");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
