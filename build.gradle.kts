import org.gradle.api.publish.maven.MavenPublication
import org.gradle.plugins.signing.SigningExtension

plugins { base }

allprojects {
    group = "dev.nxkoo.blood"
    version = rootProject.providers.gradleProperty("blood4jVersion").get()
    providers.environmentVariable("BLOOD4J_BUILD_ROOT").orNull?.let { base ->
        layout.buildDirectory.set(file("$base/$name/build"))
    }
}

tasks.wrapper {
    gradleVersion = "9.9.4"
    distributionSha256Sum = "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b"
}

val packages = listOf("runtime", "bindgen", "gradle-plugin", "reverse")
val staging = layout.buildDirectory.dir(providers.gradleProperty("stagingDir").orElse("staging"))
configure(packages.map { project(":$it") }) {
    apply(plugin = "java-library")
    apply(plugin = "maven-publish")
    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion.set(JavaLanguageVersion.of(25))
        withSourcesJar()
        withJavadocJar()
    }
    tasks.withType<JavaCompile>().configureEach {
        options.release.set(22)
        options.encoding = "UTF-8"
    }
    tasks.withType<Javadoc>().configureEach {
        (options as StandardJavadocDocletOptions).addBooleanOption("Xdoclint:all,-missing", true)
    }
    tasks.withType<Jar>().configureEach {
        from(rootProject.file("LICENSE")) { into("META-INF") }
        from(rootProject.file("NOTICE")) { into("META-INF") }
        manifest.attributes("Implementation-Version" to project.version)
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
    val moduleName = name
    extensions.configure<PublishingExtension> {
        repositories { maven { name = "staging"; url = uri(staging) } }
        if (moduleName != "gradle-plugin") {
            publications.create<MavenPublication>("library") { from(components["java"]) }
        }
        publications.withType<MavenPublication>().configureEach {
            pom {
                name.set("Blood4J $moduleName")
                description.set(if (moduleName == "reverse")
                    "Compile supported Java kernels to Blood source and native code"
                else "Java bindings for native Blood libraries")
                url.set("https://github.com/Nxkoo/Blood4J")
                licenses { license {
                    name.set("Apache License, Version 2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                } }
                developers { developer { id.set("Nxkoo"); name.set("Nxkoo") } }
                scm {
                    url.set("https://github.com/Nxkoo/Blood4J")
                    connection.set("scm:git:https://github.com/Nxkoo/Blood4J.git")
                }
            }
        }
    }
    val key = providers.environmentVariable("BLOOD4J_SIGNING_KEY")
    val publications = extensions.getByType<PublishingExtension>().publications
    if (key.isPresent) {
        apply(plugin = "signing")
        extensions.configure<SigningExtension> {
            useInMemoryPgpKeys(key.get(), providers.environmentVariable("BLOOD4J_SIGNING_PASSWORD").getOrElse(""))
            if (moduleName != "gradle-plugin" || !providers.gradleProperty("preparePortal").isPresent)
                sign(publications)
        }
    }
}

tasks.check { dependsOn(packages.map { ":$it:check" }) }
tasks.assemble { dependsOn(packages.map { ":$it:assemble" }) }
tasks.register("stage") {
    group = "publishing"
    dependsOn(packages.map { ":$it:publishAllPublicationsToStagingRepository" })
}

tasks.register<Zip>("centralBundle") {
    group = "publishing"
    description = "Assemble signed library artifacts for local inspection."
    dependsOn("stage")
    val keyAvailable = providers.environmentVariable("BLOOD4J_SIGNING_KEY").isPresent
    val release = project.version.toString()
    doFirst { check(keyAvailable) { "Set BLOOD4J_SIGNING_KEY to an ASCII-armored signing key." } }
    archiveFileName.set("blood4j-$release-central.zip")
    destinationDirectory.set(layout.buildDirectory.dir("bundles"))
    from(staging) {
        listOf("runtime", "bindgen", "reverse").forEach { module ->
            include("dev/nxkoo/blood/$module/$release/*")
        }
        exclude("**/*.asc.*")
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
