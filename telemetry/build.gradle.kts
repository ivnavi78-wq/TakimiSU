plugins {
    id("mihon.library")
    kotlin("android")
}

android {
    namespace = "mihon.telemetry"

    sourceSets {
        getByName("main") {
            // TakimiSU has no remote diagnostic or analytics SDK.
            kotlin.srcDirs("src/noop/kotlin")
            manifest.srcFile("src/noop/AndroidManifest.xml")
        }
    }
}

dependencies {
    // Keep the inherited no-op printer API source-compatible.
    implementation(sylibs.xlog)
}
