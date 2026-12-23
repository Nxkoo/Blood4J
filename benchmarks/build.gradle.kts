plugins {
    application
    id("dev.nxkoo.blood") version "1.0.1"
}

application { mainClass.set("org.openjdk.jmh.Main") }
java { toolchain.languageVersion.set(JavaLanguageVersion.of(25)) }
dependencies {
    implementation("org.openjdk.jmh:jmh-core:1.37")
    annotationProcessor("org.openjdk.jmh:jmh-generator-annprocess:1.37")
}
val preparePackage = tasks.register<Sync>("preparePackage") {
    from("../examples/bytes/src/main/blood") {
        filesMatching("package.blood") {
            filter { line -> line.replace("\"count_non_zero\"", "\"count_non_zero\", \"checked_count\"") }
        }
    }
    from("src/main/blood") { into("src") }
    into(layout.buildDirectory.dir("benchmark-package"))
}
tasks.named("compileBlood") { dependsOn(preparePackage) }
tasks.named("bloodTest") { dependsOn(preparePackage) }
blood4j {
    sourceDirectory.set(layout.buildDirectory.dir("benchmark-package"))
    moduleName.set("bytes")
    packageName.set("demo.bindings")
    className.set("ByteOps")
}
