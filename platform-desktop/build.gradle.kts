plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    // Windows/macOS probing. Linux uses the dependency-free LinuxProbe, but OSHI must still be
    // on the runtime classpath so the same jar works on every desktop.
    implementation("com.github.oshi:oshi-core:6.6.5")
}
