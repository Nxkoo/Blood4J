plugins { `java-library` }

dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation(project(":runtime"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}
