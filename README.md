# Pulse

Pulse is a cross-platform hardware inspector and real-time system monitor: it reports what the
machine is made of, what it is doing right now, and what it did over the last three months. It is a
single desktop application written in Kotlin, with a deliberately small dependency surface and no
telemetry of its own.

> **Release status — v1.2.0.** The desktop and TUI share one jar; the Linux, Windows and macOS
> builds package it. This release adds the finished Android app: seven Compose screens, a
> foreground sampling service, a live home-screen widget, a persistent SQLite store and an
> optional Shizuku tier. Two **release-signed** APKs (`local` without `INTERNET`, `sync` with it)
> are built by CI and attached here; the instrumented suite passes at API 26 and 36 on both
> flavours. What that does and does not prove is in [docs/ANDROID.md](docs/ANDROID.md); see
> [Known limitations](#known-limitations),
> [docs/IMPLEMENTATION-NOTES.md](docs/IMPLEMENTATION-NOTES.md) and the gate results in
> [docs/TEST-EVIDENCE.md](docs/TEST-EVIDENCE.md).

---

## What it does

**Hardware, honestly.** CPU package and per-core clocks, cache sizes, memory modules with part
numbers and speeds, GPU model, driver and VRAM, every physical disk with its SMART-adjacent
identity, network interfaces, battery design capacity and health, plus firmware, board and OS
identity from SMBIOS/DMI. Every value carries its provenance: *measured*, *firmware*, *estimated*
or *unavailable*. Pulse never prints a zero where the platform refused to answer.

**Real-time monitoring.** CPU utilization (total and per core), frequency, temperature and power;
memory used, available, cached, swap and pressure; disk throughput, IOPS and per-volume space;
network throughput per interface, link speed and utilisation; GPU utilisation, clocks, VRAM and
temperature where the driver exposes it; battery charge, rate and estimated time remaining.

**History that survives restarts.** Samples are rolled up into 10 s, 60 s and 900 s resolutions and
stored in a local SQLite database with bounded retention (1 hour in RAM, 24 hours at 10 s, 7 days at
60 s, 90 days at 900 s). Gaps stay gaps — nothing is interpolated.

**Processes, with the safety rails visible.** A sortable, filterable process table with CPU, RSS,
private bytes, threads, disk rates and start time. Five actions: end, suspend, resume, lower
priority, normal priority. Pulse refuses PID 1 and itself, identifies a process by pid *and* start
time so a recycled pid is never signalled, and writes every attempt to an audit log before the UI
reports it.

**Insights and alerts.** Rule-based, evidence-first observations ("CPU temperature has been above
90 °C for 12 s", with the measured series named) and alert rules with hysteresis: a threshold must
hold for N seconds to fire and stay clear for M seconds to resolve. No black-box scoring.

**Data you own.** One transfer format, three transports:

| Transport | What it is |
| --- | --- |
| `.pulsez` bundle | A single file you can move by hand. AES-256-GCM envelope with PBKDF2-SHA256 key derivation. |
| Folder backup | Rotating local backups with a retention count. |
| Remote sync | WebDAV or S3-compatible storage that *you* own. Pulse never operates a cloud. |

Segments are immutable and imports are idempotent. Per-device origin is part of the series key, so
two machines are never silently averaged together.

**A UI that behaves like an instrument.** A left rail for hardware, a graph-led overview, dense but
calm cards on the Obsidian Glass design system, a command palette (`Ctrl/Cmd+K`), a compact density
mode, dark and light themes, keyboard navigation, and a tray/HUD presence on desktop. Buttons have
real hover, pressed and focus states; every control is reachable without a mouse.

---

## Screens

| # | Screen | What it answers |
| --- | --- | --- |
| S01 | Welcome | What am I looking at, and what will be measured? |
| S02 | Overview | Is anything on this machine under stress right now? |
| S03 | CPU | How are the cores, clocks, temperature and power behaving? |
| S04 | Memory | How much is used, by what, and is the machine under pressure? |
| S05 | GPU | Which GPU is present, and what is it doing? |
| S06 | Storage | Which volumes are filling, and how fast is the disk moving data? |
| S07 | Network | Which interface is carrying traffic, and how fast? |
| S08 | Processes | What is running, and what is consuming CPU, memory or disk? |
| S09 | Process detail | What is this one process, and can I act on it safely? |
| S10 | Specifications | Exactly which hardware and firmware is in this machine? |
| S11 | History | What did the machine do over the last hour, day, week or quarter? |
| S12 | Insights | What is worth noticing, and what is the evidence? |
| S13 | Alerts | Which rules fired, when, and did they clear? |
| S14 | Settings | Theme, density, sampling rate, persistence, demo mode. |
| S15 | Data & Sync | Export, import, local backup, remote sync, retention. |
| S16 | Diagnostics | Which probes answered, how long a tick costs, what failed. |
| S17 | Menu bar & HUD | What the tray menu and always-on-top strip look like. |

---

## Build and run

Requirements: **JDK 17+**. Gradle 8.13 is used through the wrapper-less toolchain layout in this
repository's development container; any recent Gradle 8.x works.

```bash
# tests for the platform-independent core
gradle :core:test

# run from source
gradle :app-desktop:run

# self-contained jar (also produced by `gradle build`)
gradle :app-desktop:fatJar
java -jar app-desktop/build/libs/pulse-1.2.0.jar

# deterministic demo machine, useful without real hardware
java -jar app-desktop/build/libs/pulse-1.2.0.jar --demo gaming

# headless acceptance harness: paints every screen at 1440x900 and 390x844, dark and light
java -Djava.awt.headless=true -jar app-desktop/build/libs/pulse-1.2.0.jar \
     --headless-preview build/preview

# store/crypto/sampler/UI acceptance checks
java -Djava.awt.headless=true -jar app-desktop/build/libs/pulse-1.2.0.jar --selftest

# release gate: sample the real machine at 1 Hz, report tick drift, cost, history and heap
java -Djava.awt.headless=true -jar app-desktop/build/libs/pulse-1.2.0.jar --soak 120
```

CLI flags: `--demo [id]`, `--theme dark|light`, `--data <dir>`, `--selftest`, `--soak [seconds]`,
`--headless-preview <dir>`, `--only <screen>`, `--help`.

Demo scenarios: `dev` (developer workstation), `gaming` (GPU-heavy rig), `pressure` (memory
exhaustion), `thermal` (throttling chassis), `build` (CI burst) and `filled` (disk at 96 %).

---

## Install

Signed package repositories are published at
**<https://ugwanjegrandson2010.github.io/pulse/>**, alongside the install page and the repository
public key. Both repositories are signed with key
`5BBAED65A236107B2120C054E554F3BA9BB0528B`.

**Debian / Ubuntu** (arm64 today; amd64 joins when its build is published):

```bash
curl -fsSL https://ugwanjegrandson2010.github.io/pulse/key/pulse-repo.asc \
  | sudo gpg --dearmor -o /usr/share/keyrings/pulse.gpg
echo "deb [signed-by=/usr/share/keyrings/pulse.gpg] \
https://ugwanjegrandson2010.github.io/pulse/apt stable main" \
  | sudo tee /etc/apt/sources.list.d/pulse.list
sudo apt update && sudo apt install pulse
```

**Arch Linux** — one `arch=any` package, `pulse-monitor-bin`:

```bash
curl -fsSL https://ugwanjegrandson2010.github.io/pulse/key/pulse-repo.asc | sudo pacman-key --add -
sudo pacman-key --lsign-key \
  "$(curl -fsSL https://ugwanjegrandson2010.github.io/pulse/key/fingerprint.txt)"
printf '\n[pulse]\nSigLevel = Required DatabaseOptional\nServer = https://ugwanjegrandson2010.github.io/pulse/arch\n' \
  | sudo tee -a /etc/pacman.conf
sudo pacman -Sy pulse-monitor-bin
```

An Arch User Repository package (`pulse-monitor-bin`) is prepared in `packaging/aur/`; its AUR
submission is pending a maintainer account. Fedora/RHEL (`.rpm`), the portable jar and the
Windows `.exe`/`.zip` are on the
[release page](https://github.com/ugwanjegrandson2010/pulse/releases/tag/v1.2.0). How the
repositories are built, signed and verified is in [docs/PACKAGING.md](docs/PACKAGING.md).

---

## Packaging

| Artifact | How it is produced | Where it is built |
| --- | --- | --- |
| `pulse-1.2.0.jar` | `gradle :app-desktop:fatJar` | Any OS with JDK 17 |
| `pulse-1.2.0-linux-<arch>.tar.gz` | `packaging/linux/build-tarball.sh` | Linux (`x64` or `arm64`) |
| `pulse_1.2.0_<arch>.deb` | `packaging/linux/build-deb.sh` | Debian/Ubuntu (`amd64` or `arm64`) |
| `pulse-1.2.0-1.noarch.rpm` | `packaging/linux/build-rpm.sh` + `rpmbuild` | Any host with `rpmbuild`; Fedora/RHEL in CI |
| `Pulse-1.2.0-windows-x64.exe` + `pulse-1.2.0-windows-x64.zip` | `packaging/windows/build-exe.sh` + NSIS | Any host with `makensis` and `7z`; bundles Temurin 17 x64 |
| `Pulse-1.2.0-macos-arm64.dmg`, `Pulse-1.2.0-macos-x64.dmg` | `packaging/macos/build-dmg.sh` | macOS only, on Apple Silicon and Intel respectively |
| Windows `.msi` | `packaging/windows/build-msi.ps1` + WiX | Windows (optional; not a release asset) |
| Android `.apk` | `android/` (standalone Gradle build), built and signed by `.github/workflows/android.yml` | Two release-signed APKs — `local` with no `INTERNET`, `sync` with it — attached to v1.2.0; debug APKs and screenshots are in the run artifacts. The Kotlin type-checks on any host via `packaging/android/typecheck.sh`, and the on-device suite passes at API 26 and 36. Sideload only. See `docs/ANDROID.md`. |
| `SHA256SUMS` | `packaging/checksums.sh` | Any OS |
| apt repository | `packaging/repo/build-apt-repo.sh` (`apt-ftparchive` + `gpg`) | Any host with `apt-utils` |
| pacman repository | `packaging/repo/build-arch-repo.sh` (`repo-add --sign`) | Any host with `pacman-package-manager` |
| AUR `PKGBUILD` | `packaging/aur/pulse-monitor-bin/` | Any host with `makepkg` |
| Android Kotlin type-check | `packaging/android/typecheck.sh` | Any host with JDK 17 and network access |
| repository verification | `packaging/repo/verify-repos.sh` | Any host with both clients |

Desktop v1.2.0 binaries are **not code-signed** — there are no signing certificates yet. Integrity
comes from the `SHA256SUMS` manifest, and for the `.deb` and Arch packages from the signed
repositories above. Code signing and notarisation are deliberately deferred for the desktop.
Android is sideload-only with a project-owned release keystore and two flavours: `local` without
`INTERNET`, `sync` with it.

---

## Repository layout

```
core/                 platform-independent model, metrics, rollups, charts, alerts, insights,
                      pipeline, demo machine, transfer/backup/sync, and the Store contract
store-jdbc/           the SQLite/JDBC Store implementation, kept out of :core so a platform
                      without JDBC (Android) can depend on :core
remote-http/          the WebDAV and S3 remote stores, kept out of :core because java.net.http
                      does not exist on Android
platform-desktop/     LinuxProbe (/proc, /sys, DMI, hwmon), OshiProbe (Windows/macOS),
                      DemoProbe, EmptyProbe, ProcessActions
app-desktop/          AppState, Java2D design system, 17 screens, shell, tray, CLI, selftest
android/              Android app: standalone Gradle build, Compose UI, /proc probe.
                      Written but not built here — see docs/ANDROID.md
assets/fonts/         Inter and JetBrains Mono (SIL Open Font License)
packaging/            tarball, .deb, .rpm, NSIS installer, macOS .dmg, checksums
packaging/repo/       signed apt + pacman repositories, install page, verification
packaging/aur/        Arch User Repository PKGBUILD for pulse-monitor-bin
docs/                 implementation notes, packaging, Android, third-party licences, test evidence
ci/                   GitHub Actions workflows, parked outside .github/workflows (see ci/README.md)
```

Why Java2D/Swing rather than Compose Multiplatform on desktop, and what that costs, is documented
in [docs/IMPLEMENTATION-NOTES.md](docs/IMPLEMENTATION-NOTES.md). The short version: this release was
built and verified in a headless, memory-constrained container, and Java2D lets every screen be
painted to a PNG and inspected without a display. Compose remains the intended UI stack for the
next major release, and the model, probes and pipeline are already UI-agnostic.

---

## Privacy

- No analytics, no crash reporting, no phone-home, no account.
- Remote sync is opt-in and targets storage the user configures; Pulse has no server.
- Serial numbers, MAC addresses and machine identifiers are masked by default.
- The Android `local` flavour declares no `INTERNET` permission, so it cannot open a socket. It is not literally permission-free: libraries inject three non-network permissions — `WAKE_LOCK` and `RECEIVE_BOOT_COMPLETED` (androidx.work, which the widget pulls in) and an app-private signature permission (`androidx.core`). `.github/workflows/android.yml` asserts the absence of `INTERNET`.

## License

Application code: MIT (see `LICENSE`). Bundled fonts: SIL Open Font License 1.1 (see
`assets/fonts/OFL.txt`). Third-party libraries retain their own licenses; see
`docs/THIRD-PARTY.md`.

## Known limitations

- The RPM ran its packaged selftest on a Linux ARM64 container. The Windows EXE and ZIP are
  cross-built and checked on Linux; Windows install, launch, and uninstall still need native
  verification. Native macOS DMGs must pass a mount and bundled-launcher selftest before release.
- The Android APKs attached to v1.2.0 are release-signed and were installed and exercised by CI on
  KVM emulators at API 26 and 36 (both flavours, screenshots and a `/proc` report included), but
  not on a physical phone and not with Shizuku installed. System-wide `/proc` is denied to the
  app, so system CPU is either an Android 16 headroom estimate (labelled `Estimated`) or a real
  `/proc/stat` reading through the optional Shizuku tier; when neither exists the app says so
  instead of inventing a number. The host here cannot build an APK at
  all (`aapt2` has no aarch64 Linux build), which is why CI does it. See
  [docs/ANDROID.md](docs/ANDROID.md).
- Tray integration requires a desktop session with a system tray. In headless sessions Pulse
  deliberately paints PNGs instead of creating a window, and S17 documents that.
- Privileged sensors (some temperatures, per-process GPU memory on Windows) require the signed
  helper described in the plan but not shipped in v1.0.0; the UI marks those values unavailable
  rather than guessing.
- Absolute "bug-free" is not a claim software can make. What is claimed is the gate evidence in
  [docs/TEST-EVIDENCE.md](docs/TEST-EVIDENCE.md): unit tests, selftest, painted-screen review and a
  soak run, with every known defect listed.
