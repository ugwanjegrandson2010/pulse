# Android

Status: **builds, JVM tests and real-device tests all pass.** The remaining limits are a physical
phone, a production keystore and anything that needs Shizuku — see
[Verification status](#verification-status).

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
not fill the gap either. Keeping the module out of the root build means `gradle build` at the
root keeps working everywhere, including on this host.

## Shape

```
android/                        standalone Gradle build (AGP 8.9.1, Gradle 8.13, SDK 36, minSdk 26)
  app/src/main/                 manifest, resources, Kotlin
  app/src/sync/                 flavour manifest that adds android.permission.INTERNET
  app/src/test/                 JVM tests (Robolectric where the framework is needed)
  app/src/androidTest/          tests that need a device
packaging/android/typecheck.sh   the local gate that does not need aapt2
.github/workflows/android.yml    build, JVM tests, emulator runs, release attachment
```

It reuses `:core` — the same `MonitorPipeline`, `MetricRegistry`, `AlertEngine`,
`defaultAlertRules()`, `RollupPipeline`, `Format` and `Store` contract as the desktop app and the
TUI. That is only possible because `:core` was made portable: `SqliteStore` (JDBC) moved to
`:store-jdbc`, and the WebDAV/S3 remotes (`java.net.http`) moved to `:remote-http`. What remains
in `:core` is Android-safe at API 26: `java.nio.file`, `javax.crypto`, `java.util.zip`,
`java.time`, `java.net.URI`/`URLEncoder`, `java.security`, `java.io`.

The Android app is Java/Kotlin only — no Room, no Hilt, no Retrofit. Persistence is
`android.database.sqlite` behind the shared `Store` contract (`AndroidSqliteStore`), the bottom
navigation is hand-rolled, every icon is a hand-drawn Compose vector, and the glass look is
translucency plus a gradient and a hairline rather than `RenderEffect` (which is API 31+).

### What is in it

| Area | Where | Notes |
| --- | --- | --- |
| Seven screens | `ui/` | Overview, Metrics, Apps, Hardware, History, Alerts, Settings; five of them are tabs |
| Sampling engine | `PulseMonitor.kt` | One process singleton, 2 s interval, refcounted leases |
| Foreground service | `monitor/MonitorService.kt` | Keeps sampling when the app is not on screen; `specialUse` FGS type on API 34+ |
| Probe | `AndroidProbe.kt`, `probe/` | `/proc`, `StatFs`, `BatteryManager`; every unavailable source carries a reason |
| Storage | `store/AndroidSqliteStore.kt` | The same DDL the desktop store uses, ported to `android.database.sqlite` and checked by ported tests |
| Alerts | `ui/AlertsScreen.kt` | The five desktop rules from `defaultAlertRules()`, same thresholds |
| Home-screen widget | `widget/` | Pushed by the service while it runs; otherwise stamps an explicit "as of" time |
| Elevation tier | `shizuku/ShizukuTier.kt` | Optional Shizuku-backed process view; fails closed when Shizuku is absent |
| Permissions | `AndroidManifest.xml`, `ui/SettingsScreen.kt` | The three §9 explanations are verbatim; no permission is requested silently |

## What Android can and cannot provide

| Data | Source | Notes |
| --- | --- | --- |
| CPU total / I/O wait | `/proc/stat` deltas | Same computation as the desktop Linux probe |
| Memory used / available / cached / swap | `/proc/meminfo` | |
| Network rx / tx rates | `/proc/net/dev` deltas | Loopback excluded |
| Storage used | `StatFs` on the app's data directory | |
| Battery level, temperature, charging | `BatteryManager` | Reported, not measured |
| Battery time remaining | `BATTERY_PROPERTY_CHARGE_COUNTER` ÷ current | `Provenance.ESTIMATED`, and absent when the current is implausible |
| Uptime | `SystemClock.elapsedRealtime()` | |
| Own process row | `/proc/self` | The one process an unprivileged app may read |
| Other apps' processes | **not available** without elevation | The Apps screen says so instead of showing a partial list; Shizuku is the documented way over it |
| Memory modules, GPU model, firmware | **not available** | Not exposed to apps |

## Two flavours

| Flavour | Permissions | Intended use |
| --- | --- | --- |
| `local` | no network permission | The default. It cannot open a socket. |
| `sync` | `INTERNET` | The same app plus the user-owned remote backup transport. |

The `INTERNET` permission lives in a flavour manifest (`src/sync/AndroidManifest.xml`), not in
`src/main`, so `local` genuinely cannot use the network rather than merely choosing not to.

Neither flavour is literally permission-free, and the documentation no longer pretends otherwise.
The exact merged set, read off the built APKs with `aapt2 dump badging` in CI:

| Permission | Where it comes from |
| --- | --- |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | `src/main`, for `MonitorService` |
| `POST_NOTIFICATIONS` | `src/main`, for the service's notification on API 33+ |
| `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | `src/main`; "normal" permissions with no prompt, used only to read the link's rate and signal |
| `RECEIVE_BOOT_COMPLETED`, `WAKE_LOCK` | `androidx.work`, pulled in transitively by `glance-appwidget` in **both** flavours |
| `dev.pulse.android.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | `androidx.core`, app-private and signature-level, for its dynamic receivers |
| `INTERNET` | `sync` only |

`profileinstaller` never requests `android.permission.DUMP` — it guards a receiver with
`android:permission=`; a string-pool hit was once misread as a declared permission.
`InstalledPermissionsTest` pins the whole set against the installed package, so a library that
starts demanding a new one fails the build instead of widening the promise quietly.

## Verification status

| Item | State |
| --- | --- |
| `:core` is JDBC-free and `Store` is the only storage contract | **verified** — `:core:test` and `:app-desktop:selftest` pass |
| `:core` uses no `java.net.http` | **verified** — the only occurrence is in `:remote-http` |
| Android Kotlin type-checks (main, unit-test and instrumented sources) | **verified** — `packaging/android/typecheck.sh` reports `ANDROID TYPECHECK PASS` |
| JVM tests: manifest merge, probe parsers, Shizuku tier, SQLite store, widget contract | **verified** — `gradle :app:testDebugUnitTest` passes locally and in CI |
| AGP assembles both flavours, `aapt2` and all | **verified** — CI `build` job |
| `local` APK declares no `INTERNET`, `sync` does | **verified** — asserted on the built APKs in CI, and in the installed package on-device |
| Instrumented suite on a real Android (API 26 and API 36, both flavours) | **verified** — four emulator jobs green on commit `8803fef`; the Activity launched, all four test classes ran, and the package identity, permission set, §9 copy and probe consistency were checked on-device |
| An `.apk` | **built and signed in CI** for v1.2.0: `Pulse-1.2.0-android-local.apk` and `…-sync.apk` (release-signed with the project keystore), plus debug APKs in the run artifacts |

### The local gate: `packaging/android/typecheck.sh`

It sidesteps `aapt2` by downloading the platform `android.jar` (arch-independent bytecode),
walking the Compose/AndroidX POM graph to pull `classes.jar` out of each AAR — what AGP does
internally — and compiling `android/app/src/{main,test,androidTest}` with the Kotlin compiler and
the Compose plugin. It also parses every manifest and resource XML with `xml.etree` before that,
because XML forbids `--` inside comments and no local `aapt2` would catch the mistake. The `R`
class the sources compile against is not hand-written: `r-stub.py` derives it from the real `res/`
tree.

### The device gate: CI

`.github/workflows/android.yml` runs three jobs on ubuntu-24.04:

* **build** — assembles `local` and `sync`, debug and release, and asserts the permission split.
  Release APKs are signed only when the `ANDROID_KEYSTORE_*` secrets are present, and the job
  says which of the two it produced.
* **unit tests** — the Robolectric suite on the JVM.
* **instrumented** — a KVM-accelerated emulator for API 26 (the `minSdk` floor) and API 36 (the
  target), once per flavour: `InstalledPermissionsTest`, `MainActivitySmokeTest`,
  `PermissionCopyTest`, `ProbeHonestyTest`, then a `/proc` readability report taken from two
  labelled vantage points (`adb shell`, which sees more than an app, and `run-as` under the app's
  own uid) and a screenshot.

The emulator job creates its AVD with `ANDROID_AVD_HOME` pinned to `$HOME/.android/avd`, because
`avdmanager` resolves its AVD folder through `$XDG_CONFIG_HOME` (which GitHub's runner sets) while
the emulator binary only searches `$ANDROID_AVD_HOME`, `$ANDROID_SDK_HOME/avd` and
`$HOME/.android/avd`. Without the pin, `create avd` succeeds and the emulator dies with
"Unknown AVD name". The AVD uses the `pixel_2` profile (1080 × 1920, 420 dpi) so the Compose
tests run against a phone shape rather than the emulator's default skin.

### What the device actually showed

Recorded in the CI log of the API 26 run (`booted: 26`, 1080 × 1920, 420 dpi, "Starting 12 tests
… Finished 13 tests" with no failures; the extra count is the flavour-specific skip):

| Checked as | `/proc/stat`, `meminfo`, `loadavg`, `uptime`, `version` | Another process's `/proc/1/{stat,status,cmdline}` |
| --- | --- | --- |
| `adb shell` (shell uid) | readable | readable |
| `run-as dev.pulse.android` (the app's uid) | **denied** | **denied** |

That is the kernel's hidepid wall, not a Pulse bug: an unprivileged app cannot see the system's
processes. `ProbeHonestyTest` passes on that same device precisely because the probe reports the
gap with a reason instead of printing a zero. `/proc/self` remains readable, which is the one row
the Apps screen is allowed to show. No Shizuku package is installed on the image, so the elevated
tier failed closed as designed — it has never been exercised with real Shizuku. A screenshot of
each flavour/API combination is uploaded as a CI artifact (`pulse-android-emulator-api*-*`), so the
UI claim is backed by an image, not only by a green test.

The local `typecheck.sh` gate 5 exists because DEX below version 040 (which `minSdk 26` produces)
rejects spaces in a SimpleName: a backticked test name with spaces is fine on the JVM and fails at
`dexBuilder` on an emulator run that has already booted. Instrumented test names are camelCase.

## Building and testing it

CI does this on every push to `main`/`android` and on every `v*` tag; the APKs land in the run's
artifacts and, for a tag, on the release.

Locally, on an x86_64 Linux host with JDK 17 and the Android SDK:

```bash
export ANDROID_HOME=/path/to/android-sdk
cd android
gradle :app:assembleLocalDebug            # no INTERNET
gradle :app:assembleSyncDebug             # INTERNET
gradle :app:testDebugUnitTest             # JVM tests
gradle :app:connectedLocalDebugAndroidTest  # needs a running emulator or device
```

On any host with JDK 17 the type-check runs without the SDK:

```bash
PULSE_GRADLE_BIN=gradle bash packaging/android/typecheck.sh
```

## Not done yet

* **Nothing here has been installed or launched by hand.** CI did it: a KVM emulator at API 26
  and API 36 installed both flavours, launched the Activity and ran the tests. No human has tapped
  through the app on a physical phone, and no release-signed APK has been installed.
* **System-wide `/proc` is denied to the app on the emulator.** The app reports that honestly;
  the numbers the desktop shows for CPU/memory/network are not available at this elevation tier.
* **Shizuku is untested against a real Shizuku install.** The tier is written to fail closed and
  its decision logic is unit-tested, but no device in CI has Shizuku, so the elevated process list
  has never been produced. The Apps screen says so when the tier is unavailable.
* **Battery and OEM behaviour are unmeasured.** Time-remaining is derived, not sampled; doze,
  OEM task killers and thermal throttling are not characterised.
* **Sideload only.** There is no Play submission, no AAB, and no iOS app.
