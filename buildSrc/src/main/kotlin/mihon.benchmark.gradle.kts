import com.android.build.api.dsl.TestExtension
import mihon.buildlogic.configureAndroid
import mihon.buildlogic.configureTest

plugins {
    id("com.android.test")

    id("mihon.code.lint")
}

// Apply after the project AGP compatibility properties are available.
apply(plugin = "org.jetbrains.kotlin.android")

extensions.configure<TestExtension> {
    configureAndroid(this)
    configureTest()
}
