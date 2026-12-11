import com.android.build.api.dsl.LibraryExtension
import mihon.buildlogic.configureCompose

plugins {
    id("com.android.library")

    id("mihon.code.lint")
}

extensions.configure<LibraryExtension> {
    configureCompose(this)
}
