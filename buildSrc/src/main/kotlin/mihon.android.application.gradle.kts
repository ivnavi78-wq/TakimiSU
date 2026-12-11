import com.android.build.api.dsl.ApplicationExtension
import mihon.buildlogic.AndroidConfig
import mihon.buildlogic.configureAndroid
import mihon.buildlogic.configureTest

plugins {
    id("com.android.application")

    id("mihon.code.lint")
}

// Apply after the project AGP compatibility properties are available.
apply(plugin = "org.jetbrains.kotlin.android")

extensions.configure<ApplicationExtension> {
    defaultConfig {
        targetSdk = AndroidConfig.TARGET_SDK
    }
    configureAndroid(this)
    configureTest()
}
