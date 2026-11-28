plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

/**
 * The JDBC/SQLite implementation of `dev.pulse.core.store.Store`.
 *
 * It lives outside `:core` so that a platform which cannot run JDBC — Android — can depend on
 * `:core` (and the whole pipeline above it) without dragging a JDBC driver onto the classpath.
 */
dependencies {
    implementation(project(":core"))
    implementation("org.xerial:sqlite-jdbc:3.49.1.0")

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
