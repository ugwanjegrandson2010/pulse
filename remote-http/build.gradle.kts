plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

/**
 * The HTTP-backed remote stores (WebDAV, S3).
 *
 * They live outside `:core` because they use `java.net.http`, which does not exist on Android.
 * `:core` keeps the `RemoteStore` interface and the file-system implementation, so a platform
 * that cannot run `java.net.http` — Android — simply does not depend on this module.
 */
dependencies {
    implementation(project(":core"))

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "512m"
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
