// Plugin versions for the Android build. `apply false` makes them resolvable by the included
// :core project (which applies kotlin("jvm") and the serialization plugin without a version).
//
// AGP 8.9.1 is the floor for compileSdk/targetSdk 36 (the spec in pulse-10 §1): AGP 8.7 supports
// a maximum of API 35. Gradle 8.13 (pinned in CI and used locally) satisfies the 8.11.1 minimum
// this AGP declares.
plugins {
    id("com.android.application") version "8.9.1" apply false
    id("org.jetbrains.kotlin.android") version "2.1.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.1.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.1.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.21" apply false
}
