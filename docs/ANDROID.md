# Android

Status: **the Kotlin type-checks; no APK has been built.** Read
[Verification status](#verification-status) before believing anything in this directory works.

## Why it is a separate Gradle build

`android/` has its own `settings.gradle.kts` and is **not** included by the root build. Building
an Android app needs two things this repository's build container does not have:

1. the Android SDK (no `sdkmanager`-managed SDK is installed), and
2. **a native `aapt2`** — the Android Asset Packaging Tool that AGP runs to compile resources.

`aapt2` is the hard blocker. Google ships it as a native binary with exactly three classifiers,
verified by HTTP status against Google's Maven:

```text
com/android/tools/build/aapt2/8.7.3-12006047/aapt2-8.7.3-12006047-linux.jar         -> 200
com/android/tools/build/aapt2/8.7.3-12006047/aapt2-8.7.3-12006047-osx.jar           -> 200
com/android/tools/build/aapt2/8.7.3-12006047/aapt2-8.7.3-12006047-windows.jar       -> 200
com/android/tools/build/aapt2/8.7.3-12006047/aapt2-8.7.3-12006047-linux-aarch64.jar -> 404
com/android/tools/build/aapt2/8.7.3-12006047/aapt2-8.7.3-12006047-aarch64.jar       -> 404
```

There is no aarch64 Linux `aapt2`. Ubuntu's `android-sdk-build-tools` package depends on
`aapt (>= 1:10.0.0+r36~)`, `aidl`, `apksigner`, `zipalign` — **not `aapt2`** — so the distro does
not fill the gap either. On this container's aarch64 host there is nothing to run, and no device
or emulator to install to either.

Keeping the module out of the root build means `gradle build` at the root keeps working
everywhere, including here.

## Shape

```
android/
  settings.gradle.kts      standalone; pulls :core from ../core
  app/                     the Android application
    src/main/              manifest with NO permissions, Compose UI, probe, theme
    src/sync/              manifest that adds android.permission.INTERNET
```

It reuses `:core` — the same `MonitorPipeline`, `MetricRegistry`, `Format`, alert rules and
`Store` contract as the desktop app. That is only possible because `:core` was made portable:
two JVM-only concerns were moved into their own modules.

| Moved out of `:core` | Why | Now lives in |
| --- | --- | --- |
| `SqliteStore` (JDBC) | `java.sql` and the Xerial driver do not run on Android | `:store-jdbc` |
| `WebDavRemote`, `S3Remote` (`java.net.http`) | `java.net.http` does not exist on Android | `:remote-http` |

What remains in `:core` is Android-safe at API 26: `java.nio.file`, `javax.crypto`,
`java.util.zip`, `java.time`, `java.net.URI`/`URLEncoder`, `java.security`, `java.io`. The `Store`
contract stays in `:core`, with `MemoryStore` as the in-memory implementation the phone build uses.

## Two flavours

| Flavour | Permissions | Intended use |
| --- | --- | --- |
| `local` | no network permission | The default. It cannot open a socket. Note that "no permissions at all" is not achievable while the app links `androidx.core` (which injects an app-private, signature-level permission for its dynamic receivers) and `profileinstaller` (which injects `android.permission.DUMP`); neither reaches the network, and `ci/android.yml` asserts `INTERNET` is absent. |
| `sync` | `INTERNET` | The same app plus the user-owned remote backup transport. |

The permission lives in a flavour manifest (`src/sync/AndroidManifest.xml`), not in
`src/main`, so `local` genuinely cannot use the network rather than merely choosing not to.

## What Android can and cannot provide

| Data | Source | Notes |
| --- | --- | --- |
| CPU total / I/O wait | `/proc/stat` deltas | Same computation as the desktop Linux probe |
| Memory used / available / cached / swap | `/proc/meminfo` | |
| Network rx / tx rates | `/proc/net/dev` deltas | Loopback excluded |
| Storage used | `StatFs` on the app's data directory | |
| Battery level, temperature, charging | `BatteryManager` | Reported, not measured |
| Uptime | `SystemClock.elapsedRealtime()` | |
| Process table | **not available** | An unprivileged app cannot see other apps' processes. The UI says so instead of showing a partial list. |
| Memory modules, GPU, firmware | **not available** | Not exposed to apps. |

## Verification status

| Item | State |
| --- | --- |
| `:core` is JDBC-free and `Store` is the only storage contract | **verified** — `:core:test` and `:app-desktop:selftest` pass |
| `:core` uses no `java.net.http` | **verified** — the only occurrence is in `:remote-http` |
| `:store-jdbc` (desktop SQLite implementation) | **verified** — `:store-jdbc:test` passes |
| `:remote-http` (WebDAV, S3) | **verified** — `:remote-http:test` passes (compiles; there are no network tests) |
| `MemoryStore` (in-memory `Store` for Android and tests) | **verified** — `MemoryStoreTest` passes in `:core:test` |
| `android/` Kotlin (probe, monitor, Compose UI) | **type-checks** — `packaging/android/typecheck.sh` compiles all five files against a real `android.jar` (API 35), the resolved Compose/AndroidX graph and the Compose compiler plugin |
| `android/` Gradle, manifest, flavours, resources | **not built** — no `aapt2`, no SDK on this host |
| An `.apk` | **does not exist yet.** Built by CI; none is attached to any release so far. |

The Kotlin has been through a compiler, but not through a *packaging* toolchain. `aapt2` is only
needed to compile resources, so `packaging/android/typecheck.sh` sidesteps it: it downloads the
platform `android.jar` (arch-independent bytecode), walks the Compose/AndroidX POM graph to pull
`classes.jar` out of each AAR — what AGP does internally — and compiles
`android/app/src/main/kotlin` with the Kotlin compiler and the Compose plugin. It reports
`ANDROID TYPECHECK PASS`.

What that does **not** cover: resource compilation, manifest merging, dexing, packaging, and
whether the app runs. Those still need the Android SDK, which is what `ci/android.yml` provides.

## Building it

On an x86_64 Linux host (or CI) with JDK 17 and the Android SDK:

```bash
export ANDROID_HOME=/path/to/android-sdk
cd android
gradle :app:assembleLocalDebug     # no INTERNET permission
gradle :app:assembleSyncDebug      # INTERNET permission
```

`ci/android.yml` is the parked workflow that does exactly this; it lives outside
`.github/workflows/` for the same token-scope reason as `ci/build.yml` (see `ci/README.md`).

## Not done yet

* A **persistent** `Store` for Android (SQLite via `android.database.sqlite` or Room). History is
  session-only today.
* The remaining desktop screens (Metrics, Hardware, History, Processes) — only Overview exists.
* An instrumented test and a device/emulator run. No APK has ever been executed.
