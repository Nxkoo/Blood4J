plugins { application }

application {
    applicationName = "blood4j-reverse"
    mainClass.set("dev.nxkoo.blood.reverse.ReverseCli")
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

tasks.named<JavaExec>("run") {
    workingDir(rootProject.projectDir)
}

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.withType<Test>().configureEach { jvmArgs("--enable-native-access=ALL-UNNAMED") }

tasks.test {
    useJUnitPlatform { excludeTags("native") }
}

tasks.register<Test>("nativeTest") {
    group = "verification"
    description = "Run the native Java-to-Blood differential tests with the installed Blood compiler."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    useJUnitPlatform { includeTags("native") }
    // An explicit qualification request must never convert a missing compiler into a skip.
    systemProperty("blood4j.reverse.nativeRequired", "true")
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("Uses an external native toolchain") { true }
    shouldRunAfter(tasks.test)
}

tasks.withType<Zip>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.withType<Tar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
