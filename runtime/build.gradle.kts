import java.util.Properties

plugins { `java-library` }

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 22
    options.encoding = "UTF-8"
}

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

val nativeDir = providers.environmentVariable("BLOOD4J_BUILD_ROOT")
    .map { file(it).resolve("native") }
    .orElse(rootProject.layout.projectDirectory.dir("build/native").asFile)

// This task builds only the M1 test fixture. It is not part of the runtime JAR.
val windows = System.getProperty("os.name").startsWith("Windows")
val fixture = nativeDir.map {
    it.resolve(if (windows) "windows-x86_64/mathops.dll" else "linux-x86_64/libmathops.so")
}
val compileFixture = tasks.register<Exec>("compileFixture") {
    workingDir = rootDir
    inputs.dir(rootProject.file("fixtures/blood/mathops"))
    inputs.files(rootProject.fileTree("scripts") { include("*.ps1", "*.sh") })
    outputs.file(fixture)
    outputs.file(nativeDir.map { it.resolve("linux-x86_64/mathops.h") })
    if (windows) {
        val local = Properties()
        rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { local.load(it) }
        val image = providers.environmentVariable("BLOOD4J_IMAGE")
            .getOrElse(local.getProperty("blood4j.image", "blood4j-compiler:0.0.19"))
        val llvm = providers.environmentVariable("BLOOD4J_LLVM_BIN")
            .getOrElse(local.getProperty("blood4j.llvmBin", ""))
        inputs.property("image", image)
        inputs.property("llvm", llvm)
        commandLine("pwsh", "-NoProfile", "-File", "scripts/compile-windows.ps1", "-Image", image)
        if (llvm.isNotEmpty()) args("-LlvmBin", llvm)
    } else {
        commandLine("bash", "scripts/compile-fixture.sh", nativeDir.get())
    }
}

tasks.test {
    useJUnitPlatform()
    // In CI a separate job prepares native artifacts before the Java build.
    if (!providers.gradleProperty("prebuiltFixture").isPresent) dependsOn(compileFixture)
    inputs.file(fixture)
    providers.gradleProperty("probeJavaHome").orNull?.let { systemProperty("blood4j.probeJavaHome", it) }
    systemProperty("blood4j.nativeDir", nativeDir.get().absolutePath)
    systemProperty("blood4j.probeClasspath", sourceSets.test.get().output.classesDirs.asPath +
        File.pathSeparator + sourceSets.main.get().output.classesDirs.asPath)
    testLogging { events("passed", "skipped", "failed") }
}
