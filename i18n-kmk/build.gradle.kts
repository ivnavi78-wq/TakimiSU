import mihon.buildlogic.configureAndroidTarget

plugins {
    id("mihon.android.multiplatform")
    alias(libs.plugins.moko)
    id("com.github.ben-manes.versions")
}

kotlin {
    configureAndroidTarget {
        namespace = "tachiyomi.i18n.kmk"
        androidResources.enable = true
        lint.disable.addAll(listOf("MissingTranslation", "ExtraTranslation"))
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        commonMain {
            dependencies {
                api(libs.moko.core)
            }
        }
    }
}
multiplatformResources {
    resourcesClassName.set("KMR")
    resourcesPackage.set("tachiyomi.i18n.kmk")
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    compilerOptions.freeCompilerArgs.addAll(
        "-Xexpect-actual-classes",
    )
}
