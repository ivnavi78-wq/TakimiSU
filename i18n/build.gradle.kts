import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension
import mihon.buildlogic.configureAndroidTarget
import mihon.buildlogic.tasks.GenerateLocalesConfigTask
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi

plugins {
    id("mihon.android.multiplatform")
    alias(libs.plugins.moko)
    id("com.github.ben-manes.versions")
}

kotlin {
    configureAndroidTarget {
        namespace = "tachiyomi.i18n"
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

    @OptIn(ExperimentalKotlinGradlePluginApi::class)
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }
}

multiplatformResources {
    resourcesPackage.set("tachiyomi.i18n")
}

extensions.configure<KotlinMultiplatformAndroidComponentsExtension> {
    onVariants { variant ->
        val resources = variant.sources.res ?: return@onVariants
        val task = tasks.register<GenerateLocalesConfigTask>("generateLocalesConfig") {
            localeFiles.from(
                layout.projectDirectory.dir("src/commonMain/moko-resources").asFileTree.matching {
                    include("**/strings.xml")
                },
            )
            outputDir.set(layout.buildDirectory.dir("generated/localesConfig/res"))
        }
        resources.addGeneratedSourceDirectory(task) { it.outputDir }
    }
}
