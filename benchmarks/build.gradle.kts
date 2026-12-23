plugins {
    application
    id("dev.nxkoo.blood") version "0.2.0"
}

application { mainClass.set("org.openjdk.jmh.Main") }
java { toolchain.languageVersion.set(JavaLanguageVersion.of(25)) }
dependencies {
    implementation("org.openjdk.jmh:jmh-core:1.37")
    annotationProcessor("org.openjdk.jmh:jmh-generator-annprocess:1.37")
}
blood4j {
    sourceDirectory.set(layout.projectDirectory.dir("../examples/bytes/src/main/blood"))
    moduleName.set("bytes")
    packageName.set("demo.bindings")
    className.set("ByteOps")
}
