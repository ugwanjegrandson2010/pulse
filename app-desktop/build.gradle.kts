plugins {
    kotlin("jvm")
    application
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(project(":platform-desktop"))
    // Terminal raw mode, size and Windows console support for `pulse --tui`. Rendering,
    // layout and key decoding are Pulse's own code (see docs/TUI.md).
    implementation("org.jline:jline-terminal:3.30.17")
    implementation("org.jline:jline-terminal-jna:3.30.17")
    runtimeOnly("org.xerial:sqlite-jdbc:3.49.1.0")
}

application {
    mainClass.set("dev.pulse.app.MainKt")
    applicationDefaultJvmArgs = listOf("-Xmx512m", "-Dfile.encoding=UTF-8")
}

sourceSets["main"].resources.srcDir("../assets")

/** Self-contained jar: one file runs on any desktop JRE 17+. */
val fatJar by tasks.registering(Jar::class) {
    archiveFileName.set("pulse-1.0.0.jar")
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes(
            "Main-Class" to "dev.pulse.app.MainKt",
            "Implementation-Title" to "Pulse",
            "Implementation-Version" to "1.0.0"
        )
    }
    from(sourceSets.main.get().output)
    from(listOf(rootProject.file("LICENSE"), rootProject.file("docs/THIRD-PARTY.md"))) {
        into("META-INF/pulse")
    }
    dependsOn(configurations.runtimeClasspath)
    from({
        configurations.runtimeClasspath.get()
            .filter { it.name.endsWith(".jar") }
            .map { zipTree(it) }
    })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/9/module-info.class")
}

/** Headless acceptance harness, also wired to `gradle renderAll`. */
tasks.register<JavaExec>("renderAll") {
    group = "verification"
    description = "Paints every screen at desktop and phone sizes in both themes."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("dev.pulse.app.MainKt")
    args("--headless-preview", layout.buildDirectory.dir("preview").get().asFile.absolutePath)
    jvmArgs("-Xmx700m", "-Djava.awt.headless=true", "-Dpulse.assets=${rootProject.projectDir}/assets")
}

tasks.register<JavaExec>("selftest") {
    group = "verification"
    description = "Runs the sampler, store round-trip and unavailable-path checks."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("dev.pulse.app.MainKt")
    args("--selftest")
    jvmArgs("-Xmx600m", "-Djava.awt.headless=true")
}

tasks.build {
    dependsOn(fatJar)
}
