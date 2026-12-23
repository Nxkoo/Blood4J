plugins { base }

allprojects {
    group = "dev.nxkoo.blood"
    version = "0.1.0-SNAPSHOT"
    providers.environmentVariable("BLOOD4J_BUILD_ROOT").orNull?.let { base ->
        layout.buildDirectory.set(file("$base/$name/build"))
    }
}

tasks.wrapper {
    gradleVersion = "9.9.4"
    distributionSha256Sum = "b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b"
}

tasks.check { dependsOn(":runtime:check") }
tasks.assemble { dependsOn(":runtime:assemble") }
