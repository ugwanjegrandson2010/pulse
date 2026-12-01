import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing, when the CI (or a developer) supplies a keystore.
//
// The keystore never lives in this repository: CI writes it from the ANDROID_KEYSTORE_BASE64
// secret to a path in its own workspace and points ANDROID_KEYSTORE_FILE at it. When no keystore
// is present — a local build, or a fork without the secret — the release build type is skipped
// entirely rather than silently producing a debug-signed artifact under a release name, because
// an artifact whose signature we cannot name is an artifact we cannot honestly publish.
val releaseKeystorePath: String? = System.getenv("ANDROID_KEYSTORE_FILE")
    ?.takeIf { it.isNotBlank() && file(it).exists() }
val releaseKeystorePassword: String? = System.getenv("ANDROID_KEYSTORE_PASSWORD")
val releaseKeyAlias: String? = System.getenv("ANDROID_KEY_ALIAS")
val releaseKeyPassword: String? = System.getenv("ANDROID_KEY_PASSWORD")
val hasReleaseSigning = releaseKeystorePath != null &&
    releaseKeystorePassword != null && releaseKeyAlias != null && releaseKeyPassword != null

android {
    namespace = "dev.pulse.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.pulse.android"
        // API 26 is the floor: :core uses java.nio.file and java.time without desugaring.
        minSdk = 26
        // pulse-10 §1 mandates targetSdk 36. At 35+ edge-to-edge is enforced by the platform, so
        // the window insets handling in MainActivity is not decoration, it is load-bearing.
        targetSdk = 36
        versionCode = 3
        versionName = "1.2.0"
        resourceConfigurations += listOf("en")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Two flavours, exactly as the plan promised: `local` has no INTERNET permission at all,
    // `sync` adds it for user-owned remote backup. The permission lives in a flavour manifest,
    // so the merged manifest for `local` genuinely cannot reach the network.
    flavorDimensions += "connectivity"
    productFlavors {
        create("local") { dimension = "connectivity" }
        create("sync") { dimension = "connectivity" }
    }

    buildFeatures {
        compose = true
        // `BuildConfig.FLAVOR` is what the instrumented permission test keys off: the flavour's
        // identity as the build sees it, rather than the test inferring it from the permissions
        // it is supposed to be checking.
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            // Deliberately NOT minified, and this is a decision rather than an oversight.
            //
            // R8 keep rules are verifiable only by running the shrunken app, and this repository
            // cannot run an app (no emulator locally, no device). Shipping a minified APK we have
            // never executed would trade a real size win for an unmeasurable risk of a
            // NoSuchMethodError on a user's phone. The debug and release artifacts are therefore
            // built from the same code with the same linking, differing only in signature — a
            // claim CI can prove with `aapt2 dump badging` + `apksigner verify`.
            // Minification returns when a device-side test exists to catch what it breaks.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            // Debug stays the local-development build; it signs with the debug key as always.
            applicationIdSuffix = ""
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/DEPENDENCIES", "/META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }

    testOptions {
        unitTests {
            // Robolectric needs the real android.jar on the test classpath, not AGP's mockable
            // stub, because the SQLite and BatteryManager paths are what we are testing.
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Navigation: type-safe routes plus predictive back (androidx.navigation 2.8 is the first
    // line with the back-dispatch integration the manifest flag turns on).
    implementation("androidx.navigation:navigation-compose:2.8.9")

    // Persistence is plain `android.database.sqlite`, not Room: the schema is already written and
    // tested in pulse-07 / SqliteStore, so a generated entity layer would only add a second source
    // of truth to drift. No library is needed for it — the framework class is in android.jar.

    // Spec export/transfer: :core's Bundle format is kotlinx.serialization. :core declares it as
    // `implementation`, so it is not on this module's compile classpath unless named here; the
    // version matches :core exactly so Gradle resolves one copy.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    // Home-screen widget (pulse-14 M4 stretch goal, made real-time: it mirrors the running
    // sampler instead of relying on the platform's 30-minute floor).
    implementation("androidx.glance:glance:1.1.1")
    implementation("androidx.glance:glance-appwidget:1.1.1")

    // Privileged process view. Fail-closed: the gate decides, this library only carries binder
    // calls that the whitelist in shizuku/Whitelist.kt has already authorised.
    implementation("dev.rikka.shizuku:api:13.1.5")

    // `sync`-flavour only: deferred, guaranteed backup work.
    //
    // Note this does NOT remove WorkManager from `local`: glance-appwidget pulls in
    // work-runtime 2.7.1 transitively, so the scheduler is in both flavours (it brings
    // RECEIVE_BOOT_COMPLETED and WAKE_LOCK with it — see InstalledPermissionsTest). What stays
    // sync-only is the *backup* worker and the newer 2.10.5 runtime the sync flavour declares.
    "syncImplementation"("androidx.work:work-runtime-ktx:2.10.5")

    debugImplementation("androidx.compose.ui:ui-tooling")

    // Unit tests (Robolectric runs these on the JVM; CI runs them, this host cannot).
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core-ktx:1.7.0")
    testImplementation("androidx.test.ext:junit-ktx:1.3.0")

    // Instrumented tests (emulator, CI only). `ui-test-manifest` is debug-only because it only
    // exists to let the test runner launch an Activity declared by the test itself.
    androidTestImplementation("androidx.test:core-ktx:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit-ktx:1.3.0")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
