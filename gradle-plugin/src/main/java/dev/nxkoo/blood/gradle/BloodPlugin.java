package dev.nxkoo.blood.gradle;

import org.gradle.api.*;
import org.gradle.api.plugins.JavaApplication;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.testing.Test;

import java.io.IOException;
import java.io.File;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
        var searchPath = env.environmentVariable("PATH").orElse("");
        File projectDirectory = layout.getProjectDirectory().getAsFile();
        ext.getSourceDirectory().convention(layout.getProjectDirectory().dir("src/main/blood"));
        ext.getModuleName().convention(project.getName().toLowerCase(Locale.ROOT).replace('-', '_'));
        ext.getPackageName().convention("blood");
        ext.getClassName().convention("Bindings");
        ext.getTargets().convention(List.of(windows ? "windows-x86_64" : "linux-x86_64"));
        ext.getDockerImage().convention(env.environmentVariable("BLOOD4J_IMAGE")
            .orElse(windows ? "blood4j-compiler:0.0.23" : ""));
        var local = env.fileContents(layout.getProjectDirectory().file("local.properties")).getAsText()
            .map(text -> text.lines().filter(line -> line.startsWith("blood4j.llvmBin="))
                .map(line -> line.substring(line.indexOf('=') + 1).strip()).findFirst().orElse(""));
        ext.getLlvmBin().convention(env.environmentVariable("BLOOD4J_LLVM_BIN")
            .orElse(env.gradleProperty("blood4j.llvmBin")).orElse(local).orElse(""));
        ext.getBloodExecutable().convention("blood");
        ext.getClangExecutable().convention("clang");
        ext.getWindowsCompilerWorkers().convention(Math.max(1, Math.min(4, project.getGradle().getStartParameter().getMaxWorkerCount())));

        project.getDependencies().add("implementation", "dev.nxkoo.blood:runtime:" + version());
        var tasks = project.getTasks();
        var build = layout.getBuildDirectory();
        var nativeBuild = tasks.register("compileBlood", CompileBlood.class, task -> {
            configure(task, ext, "Compile the Blood package and verify its ABI.");
            task.mustRunAfter("clean");
            task.getDestination().set(build.dir("blood4j/native"));
            task.getWindowsCompilerWorkers().set(ext.getWindowsCompilerWorkers());
            task.getInputs().files(ext.getSourceDirectory().getAsFileTree().matching(f -> f.exclude("**/.blood/**")))
                .withPropertyName("bloodSources")
                .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE);
            task.getInputs().property("compilerIdentity", ext.getDockerImage().flatMap(image -> {
                if (!image.isBlank()) {
                    return env.exec(e -> e.commandLine("docker", "image", "inspect", "--format={{.Id}}", image))
                        .getStandardOutput().getAsText();
                }
                var compiler = env.exec(e -> e.commandLine(ext.getBloodExecutable().get(), "--version"));
                var clang = env.exec(e -> e.commandLine(ext.getClangExecutable().get(), "--version"));
                return compiler.getStandardOutput().getAsText().zip(clang.getStandardOutput().getAsText(), String::concat);
            }));
            // A replacement compiler may report the same version. Track actual executable bytes
            // for locally installed tools; in Docker the immutable image identity covers them.
            task.getInputs().files(ext.getDockerImage().flatMap(image -> image.isBlank()
                ? ext.getBloodExecutable().zip(ext.getClangExecutable(), List::of)
                    .zip(env.environmentVariable("BLOOD_CC").orElse(""), (tools, extra) -> {
                        var all = new ArrayList<>(tools);
                        if (!extra.isBlank()) all.add(extra);
                        return all;
                    }).zip(searchPath, (tools, path) -> nativeExecutables(tools, path, projectDirectory, windows))
                : env.provider(List::<File>of)))
                .withPropertyName("nativeCompilerExecutables").withPathSensitivity(org.gradle.api.tasks.PathSensitivity.ABSOLUTE);
            task.getInputs().property("localCompilerEnvironment", ext.getDockerImage().flatMap(image -> image.isBlank()
                ? env.environmentVariable("BLOOD_CC").orElse("").zip(searchPath, (cc, path) -> List.of(cc, path))
                : env.provider(List::<String>of)));
            if (windows) {
                task.getInputs().property("linkerIdentity", ext.getTargets().flatMap(targets -> !targets.contains("windows-x86_64")
                    ? env.provider(() -> "not-requested") : ext.getLlvmBin().flatMap(bin -> {
                    String prefix = bin.isBlank() ? "" : bin + java.io.File.separator;
                    var cc = env.exec(e -> e.commandLine(prefix + "clang.exe", "--version"));
                    var ld = env.exec(e -> e.commandLine(prefix + "lld-link.exe", "--version"));
                    return cc.getStandardOutput().getAsText().zip(ld.getStandardOutput().getAsText(), String::concat);
                })));
                task.getInputs().files(ext.getTargets().flatMap(targets -> !targets.contains("windows-x86_64")
                    ? env.provider(List::<File>of) : ext.getLlvmBin().zip(searchPath, (bin, path) -> nativeExecutables(
                    List.of("clang.exe", "lld-link.exe"), bin.isBlank() ? path : bin + File.pathSeparator + path,
                    projectDirectory, true))))
                    .withPropertyName("windowsToolExecutables").withPathSensitivity(org.gradle.api.tasks.PathSensitivity.ABSOLUTE);
                // Track the concrete imported libraries in a configured developer shell, and the
                // installed SDK/MSVC candidates when the linker will auto-discover its shell.
                var programFilesX86 = env.environmentVariable("ProgramFiles(x86)").orElse("");
                var vsInstall = env.environmentVariable("VCToolsInstallDir").orElse("")
                    .zip(env.environmentVariable("VSCMD_ARG_TGT_ARCH").orElse(""),
                        (vc, arch) -> !vc.isBlank() && arch.equalsIgnoreCase("x64"))
                    .flatMap(configured -> configured ? env.provider(() -> "") : programFilesX86.flatMap(programs -> {
                        if (programs.isBlank()) return env.provider(() -> "");
                        Path vswhere = Path.of(programs, "Microsoft Visual Studio", "Installer", "vswhere.exe");
                        if (!Files.isRegularFile(vswhere)) return env.provider(() -> "");
                        return env.exec(spec -> {
                            spec.commandLine(vswhere.toString(), "-latest", "-products", "*", "-requires",
                                "Microsoft.VisualStudio.Component.VC.Tools.x86.x64", "-property", "installationPath");
                            spec.setIgnoreExitValue(true);
                        }).getStandardOutput().getAsText().map(String::strip);
                    }));
                var sdkInputs = env.environmentVariable("LIB").orElse("")
                    .zip(env.environmentVariable("VCToolsInstallDir").orElse(""), List::of)
                    .zip(programFilesX86, (values, programs) -> List.of(values.get(0), values.get(1), programs))
                    .zip(vsInstall, (values, vs) -> NativeSdkInputs.windows(values.get(0), values.get(1), values.get(2), vs));
                task.getInputs().files(ext.getTargets().flatMap(targets -> targets.contains("windows-x86_64")
                    ? sdkInputs : env.provider(List::<File>of)))
                    .withPropertyName("windowsSdkLibraries").withPathSensitivity(org.gradle.api.tasks.PathSensitivity.ABSOLUTE);
                for (String variable : List.of("LIB", "VCToolsInstallDir", "VCToolsVersion", "WindowsSdkDir",
                    "WindowsSDKVersion", "VSCMD_ARG_TGT_ARCH", "CCC_OVERRIDE_OPTIONS", "PATH")) {
                    task.getInputs().property("windowsEnvironment." + variable, env.environmentVariable(variable).orElse(""));
                }
            }
        });
        tasks.register("initBlood", InitBlood.class, task -> configure(task, ext, "Create a new Blood package."));
        tasks.register("bloodDoctor", BloodDoctor.class, task -> configure(task, ext, "Inspect native build tools."));
        var tests = tasks.register("bloodTest", BloodTest.class, task -> {
            configure(task, ext, "Run Blood package tests.");
            task.mustRunAfter("clean");
            task.getInputs().dir(ext.getSourceDirectory());
        });
        tasks.named("check").configure(task -> task.dependsOn(tests));
        var rawArtifacts = nativeBuild.flatMap(CompileBlood::getDestination);
        var validatedAbi = tasks.register("validateBloodAbi", ValidateBloodAbi.class, task -> {
            task.setGroup("blood4j");
            task.setDescription("Verify raw Clang and Win64 signatures and write the canonical ABI.");
            task.getTargets().set(ext.getTargets());
            task.getArtifacts().set(rawArtifacts);
            // Track optional files even when absent: addition/removal must invalidate validation.
            task.getEvidenceFiles().from(rawArtifacts.map(dir -> List.of(
                dir.file("linux-x86_64.json").getAsFile(), dir.file("windows-x86_64.json").getAsFile(),
                dir.file("windows-x86_64/exports.txt").getAsFile())));
            task.getSnapshot().set(build.file("blood4j/abi/signatures.txt"));
        });
        var abiSnapshot = validatedAbi.flatMap(ValidateBloodAbi::getSnapshot);
        var sources = tasks.register("generateBloodBindings", GenerateBindings.class, task -> {
            task.setGroup("blood4j");
            task.getModuleName().set(ext.getModuleName());
            task.getPackageName().set(ext.getPackageName());
            task.getClassName().set(ext.getClassName());
            task.getArtifacts().set(rawArtifacts);
            task.getAbiSnapshot().set(abiSnapshot);
            task.getDestination().set(build.dir("generated/sources/blood4j/main"));
        });
        var resources = tasks.register("packageBloodNatives", PackageNatives.class, task -> {
            task.setGroup("blood4j");
            task.getModuleName().set(ext.getModuleName());
            task.getTargets().set(ext.getTargets());
            task.getArtifacts().set(rawArtifacts);
            task.getAbiSnapshot().set(abiSnapshot);
            task.getNativeInputs().from(rawArtifacts.flatMap(dir -> ext.getTargets().zip(ext.getModuleName(), (targets, module) -> {
                var inputs = new ArrayList<java.io.File>();
                for (String target : targets) {
                    inputs.add(dir.file(target.equals("windows-x86_64") ? target + "/" + module + ".dll" : "lib" + module + ".so").getAsFile());
                    inputs.add(dir.file(target + "/toolchain.txt").getAsFile());
                }
                return inputs;
            })));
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

    static List<File> nativeExecutables(List<String> names, String path, File directory, boolean windows) {
        var result = new ArrayList<File>();
        for (String name : names) {
            Path requested = Path.of(name);
            if (requested.isAbsolute() || requested.getNameCount() > 1 || name.startsWith(".")) {
                result.add(directory.toPath().resolve(requested).normalize().toFile());
                continue;
            }
            var candidates = windows && !name.contains(".") ? List.of(name, name + ".exe", name + ".cmd", name + ".bat") : List.of(name);
            boolean found = false;
            for (String entry : path.split(java.util.regex.Pattern.quote(File.pathSeparator), -1)) {
                String folder = entry.strip();
                if (folder.length() >= 2 && folder.startsWith("\"") && folder.endsWith("\"")) folder = folder.substring(1, folder.length() - 1);
                for (String candidate : candidates) {
                    Path tool;
                    try { tool = directory.toPath().resolve(Path.of(folder)).resolve(candidate).normalize(); }
                    catch (java.nio.file.InvalidPathException malformed) { continue; }
                    if (Files.isRegularFile(tool)) {
                        result.add(tool.toFile());
                        found = true;
                        break;
                    }
                }
                if (found) break;
            }
        }
        return List.copyOf(result);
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
