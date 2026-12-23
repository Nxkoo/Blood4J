plugins {
    application
    id("dev.nxkoo.blood") version "1.0.0-rc.1"
}

application { mainClass.set("demo.Main") }
java { toolchain.languageVersion.set(JavaLanguageVersion.of(25)) }
tasks.withType<JavaCompile>().configureEach { options.release.set(22) }

blood4j {
    moduleName.set("bytes")
    packageName.set("demo.bindings")
    className.set("ByteOps")
    if (providers.gradleProperty("portable").isPresent) targets.set(listOf("windows-x86_64", "linux-x86_64"))
}
