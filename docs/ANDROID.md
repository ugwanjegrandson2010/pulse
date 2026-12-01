# Android

Status: **the APKs are built; the app has never been run.** Read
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
| `local` | no network permission | The default. It cannot open a socket. Note that "no permissions at all" is not achievable: `androidx.work` (pulled in transitively by `glance-appwidget`, in both flavours) injects `WAKE_LOCK` and `RECEIVE_BOOT_COMPLETED`, and `androidx.core` injects an app-private, signature-level permission for its dynamic receivers; none of the three reaches the network, and `.github/workflows/android.yml` asserts `INTERNET` is absent. |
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
| `android/` Gradle, manifest, flavours, resources | **built by CI** — `.github/workflows/android.yml` assembles both flavours on the `v1.1.0` tag |
| An `.apk` | **exists** for v1.1.0: `Pulse-1.1.0-android-local-debug.apk` and `…-sync-debug.apk`, attached to the release. Debug-signed; **never executed** — no device and no emulator. |

The Kotlin has been through a compiler, and the whole app has been through AGP. `aapt2` has no
aarch64 Linux build, so the two halves are verified in different places: this host type-checks the
Kotlin, and CI packages it.

`packaging/android/typecheck.sh` sidesteps `aapt2` by downloading the platform `android.jar`
(arch-independent bytecode), walking the Compose/AndroidX POM graph to pull `classes.jar` out of
each AAR — what AGP does internally — and compiling `android/app/src/main/kotlin` with the Kotlin
compiler and the Compose plugin. It reports `ANDROID TYPECHECK PASS`.

CI then builds `localDebug` and `syncDebug` on ubuntu-24.04, asserts the `local` APK declares no
`INTERNET` (and `sync` does), and uploads both. What is still untested is everything that needs a
device: installation, launch, the Compose UI rendering, and the probe's readings on real hardware.

## Building it

CI does this on every push to `main` and on every `v*` tag; the APKs land in the run's artifacts.

To reproduce locally on an x86_64 Linux host with JDK 17 and the Android SDK:

```bash
export ANDROID_HOME=/path/to/android-sdk
cd android
gradle :app:assembleLocalDebug     # no INTERNET
gradle :app:assembleSyncDebug      # INTERNET
# APKs land in app/build/outputs/apk/<flavour>/debug/
```

`.github/workflows/android.yml` is the enabled workflow (it was parked in `ci/` until the token
gained `workflow` scope). `ci/build.yml` is still parked — see `ci/README.md`.

## Not done yet

* A **persistent** `Store` for Android (SQLite via `android.database.sqlite` or Room). History is
  session-only today.
* The remaining desktop screens (Metrics, Hardware, History, Processes) — only Overview exists.
* **Running it.** No device and no emulator, so the APKs have never been installed or launched and
  the Compose UI has never been drawn. Everything above the build is unverified.
