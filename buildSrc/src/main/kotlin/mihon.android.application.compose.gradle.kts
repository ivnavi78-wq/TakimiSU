import com.android.build.api.dsl.ApplicationExtension
import mihon.buildlogic.configureCompose

plugins {
    id("com.android.application")

    id("mihon.code.lint")
}

// Apply after the project AGP compatibility properties are available.
apply(plugin = "org.jetbrains.kotlin.android")

extensions.configure<ApplicationExtension> {
    configureCompose(this)
}
