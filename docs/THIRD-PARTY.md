# Third-party components

These are the components Pulse bundles or uses at build time.

| Component | Version | License | Used for |
| --- | --- | --- | --- |
| Kotlin standard library | 2.1.21 | Apache-2.0 | Language and runtime |
| kotlinx-coroutines-core | 1.10.2 | Apache-2.0 | Core concurrency primitives |
| kotlinx-serialization-json | 1.8.1 | Apache-2.0 | Manifest and bundle metadata |
| sqlite-jdbc (Xerial) | 3.49.1.0 | Apache-2.0 | Local history database |
| OSHI | 6.6.5 | MIT | Windows/macOS hardware and process probes |
| JLine terminal / JLine terminal JNA | 3.30.17 | Apache-2.0 | `pulse --tui`: raw mode, terminal size, Windows console |
| SLF4J API | 2.0.x (transitive) | MIT | OSHI logging facade |
| JNA / JNA Platform | 5.x (transitive) | Apache-2.0 / LGPL-2.1 | OSHI native access |
| Inter | bundled TTF | SIL OFL 1.1 | UI display typeface |
| JetBrains Mono | bundled TTF | SIL OFL 1.1 | Numeric and monospace typeface |

Build-time only: Gradle 8.13 (Apache-2.0), Kotlin Gradle plugin (Apache-2.0), JUnit 5 (EPL-2.0).

The Windows EXE and portable ZIP bundle Eclipse Temurin 17.0.21.1+2 (GPL-2.0 with the Classpath
Exception). See the notices in the bundled `runtime/legal` directory and the corresponding
[Adoptium release and source archive](https://github.com/adoptium/temurin17-binaries/releases/tag/jdk-17.0.21.1%2B2).

## Notes

- JNA is dual-licensed under Apache-2.0 or LGPL-2.1. Pulse relies on the Apache-2.0 option.
- JLine is used only by the terminal interface; rendering, layout, colours and key decoding
  are Pulse's own code (`app-desktop/src/main/kotlin/dev/pulse/tui`).
- SQLite itself is in the public domain; the JDBC driver is Apache-2.0.
- Fonts are redistributed unmodified with their license file in `assets/fonts/OFL.txt`.
- No analytics, advertising, crash-reporting or telemetry SDK is present.
