import mihon.buildlogic.AndroidConfig
import mihon.buildlogic.configureAndroidKotlin
import mihon.buildlogic.configureAndroidTarget
import mihon.buildlogic.configureTest
import mihon.buildlogic.libs
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("mihon.code.lint")
}

extensions.configure<KotlinMultiplatformExtension> {
    configureAndroidTarget {
        minSdk = AndroidConfig.MIN_SDK
        compileSdk {
            version = release(AndroidConfig.COMPILE_SDK) {
                minorApiLevel = AndroidConfig.COMPILE_SDK_MINOR
            }
        }
        enableCoreLibraryDesugaring = true
        // The Android-KMP target needs a host test variant for JVM consumers.
        withHostTest { }
    }
}

configureAndroidKotlin()
configureTest()

dependencies {
    add("coreLibraryDesugaring", libs.desugar)
}
