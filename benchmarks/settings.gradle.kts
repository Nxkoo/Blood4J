pluginManagement {
    val staging = providers.gradleProperty("staging").orNull
    plugins { id("dev.nxkoo.blood") version providers.gradleProperty("blood4jVersion").getOrElse("1.2.0") }
    repositories {
        if (staging != null) maven { url = uri(staging) }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        providers.gradleProperty("staging").orNull?.let { maven { url = uri(it) } }
        mavenCentral()
    }
}
rootProject.name = "benchmarks"

if (!providers.gradleProperty("staging").isPresent) includeBuild("..")
