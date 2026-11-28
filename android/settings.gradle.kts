// Standalone Gradle build for the Android app.
//
// It is deliberately NOT part of the root build: building Android needs the Android SDK and a
// native aapt2, and this repository's build container has neither. Keeping it separate means
// `gradle build` at the root keeps working everywhere, and the Android app is built on a host
// that actually has the SDK:
//
//   cd android && gradle :app:assembleLocalDebug
//
// It reuses the same platform-independent :core as the desktop app, straight from ../core.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "pulse-android"

include(":core")
project(":core").projectDir = file("../core")

include(":app")
