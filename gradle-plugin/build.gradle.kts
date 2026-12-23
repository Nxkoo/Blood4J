plugins { `java-gradle-plugin` }

dependencies {
    implementation(project(":bindgen"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

gradlePlugin {
    plugins {
        create("blood4j") {
            id = "dev.nxkoo.blood"
            implementationClass = "dev.nxkoo.blood.gradle.BloodPlugin"
            displayName = "Blood4J"
            description = "Compile Blood packages and generate Java FFM bindings"
            tags.set(listOf("blood", "java", "ffi", "native"))
        }
    }
    website.set("https://github.com/Nxkoo/Blood4J")
    vcsUrl.set("https://github.com/Nxkoo/Blood4J.git")
}

tasks.processResources {
    val release = project.version.toString()
    inputs.property("blood4jVersion", release)
    filesMatching("blood4j.version") { expand("version" to release) }
}
tasks.processResources {
    from(rootProject.file("scripts/link-windows.ps1")) { into("dev/nxkoo/blood/gradle") }
}

tasks.test {
    dependsOn(":stage")
    val staged = rootProject.layout.buildDirectory.dir("staging")
    systemProperty("staging", staged.get().asFile.toURI().toString())
    systemProperty("release", project.version.toString())
    val llvm = rootProject.file(".gradle/toolchains/llvm-21.1.8/bin")
    if (llvm.isDirectory && System.getenv("BLOOD4J_LLVM_BIN") == null)
        environment("BLOOD4J_LLVM_BIN", llvm.absolutePath)
    testLogging { events("passed", "skipped", "failed") }
}
