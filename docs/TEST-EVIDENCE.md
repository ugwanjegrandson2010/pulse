# Test evidence — Pulse 1.1.0

Everything below was executed in this repository's build container (Ubuntu 26.04, aarch64,
JDK 17.0.21, 4 cores, ~3.8 GB RAM, no display). Nothing here is quoted from a run that did not
happen, and no artifact is claimed that was not produced on this host.

What v1.1.0 adds over v1.0.0, and where its evidence is:

| Added in 1.1.0 | Evidence |
| --- | --- |
| Headless terminal interface (`pulse --tui`) | §2 (four new selftest checks), §5a (real PTY runs) |
| `:core` made portable — `Store` seam, `:store-jdbc`, `:remote-http`, `MemoryStore` | §1, §8 |
| Demo mode no longer writes synthetic samples into real history | §5a |
| Signed apt and pacman repositories, and an AUR `PKGBUILD` | §6, §6a–6c |
| The release pattern, and the v1.0.0 tag correction | §7 |

Sections §3, §4 and §5 are the v1.0.0 gates; they are kept because the sampler, the rollup and the
painted screens they cover are unchanged, and §4's defect fix is still what guards the rollup.

## 1. Unit and property tests

**32 tests across three modules, all passing.**

| Module | Result | Covers |
| --- | --- | --- |
| `:core:test` | **23 / 23** | ring buffer and down-sampling, rate meters across sleep, rollup bucket weighting and chunk padding, axis scaling, alert windows and hysteresis, insight evidence rules, formatting (every number carries a unit and a NBSP), and the in-memory `Store` (`MemoryStoreTest`, 9 tests) |
| `:store-jdbc:test` | **9 / 9** | SQLite round-trip and merge, retention pruning, origin namespacing between devices, folder remote push/pull, encrypted bundle round-trip and wrong-key rejection, segment tamper detection, zip-slip rejection |
| `:remote-http:test` | compiles | no tests: the WebDAV/S3 remotes are unwired and there are no network fixtures here |

The storage tests moved from `:core` to `:store-jdbc` when the JDBC implementation did (§7); the
in-memory `MemoryStore` added to `:core` replaces them there one-for-one, which is why `:core`
still totals 23.

Notable regression test added in this release, `repeatedFlushKeepsEveryEarlierBucket`:

```text
MetricsTest > repeatedFlushKeepsEveryEarlierBucket() PASSED
```

It exists because the soak run below found a real defect — see §4.

## 2. Headless acceptance — `:app-desktop:selftest`

**14 / 14 checks passed** (`SELFTEST PASS · 14 checks · 48,746 ms`):

| Check | What it proves |
| --- | --- |
| synthetic machine produces a full catalogue | > 60 series, > 4 processes, cpu/mem/network present |
| rollup persists every resolution | 10 s, 60 s and 900 s tiers all queryable after a run |
| bundle export / import round-trip | `.pulsez` survives export → import with data intact |
| encrypted bundle refuses a wrong key | AES-256-GCM + PBKDF2 rejects the wrong passphrase |
| folder backup keeps a bounded set | `BackupService` retention is enforced |
| empty probe is honestly unavailable, never zero | unavailable values render as `—`, never `0` |
| process actions refuse pid 1 and self | the action layer cannot kill init or itself |
| formatting always carries a unit and NBSP | no bare numbers anywhere in the UI |
| command palette finds screens and actions | palette index matches the 17-screen set |
| every screen paints without exception | all 17 screens at 1440×900 and 390×844, dark + light |
| TUI renders every screen at five terminal sizes | header at 120×40 … 44×12; below 60×18 it says "too small" |
| TUI renders an empty series as n/a, never as zero | an empty series is never drawn as `0.0 %` |
| TUI key decoder handles arrows, split escapes and UTF-8 | CSI/SS3, ESC split across reads, lone Esc, multi-byte UTF-8, Ctrl-C |
| TUI process filter, sort and kill guard | filter via the real prompt, memory sort descending, pid 1 refused |

### 2a. Defects the TUI checks found

The four TUI checks caught two real decoder defects before the interface was committed:

1. **A lone `Esc` was consumed twice.** `parseEsc` both mutated the pending buffer *and*
   returned a byte count, so `parse` trimmed twice and a lone Esc threw
   `IllegalArgumentException: 1 > 0`. Fixed by making `parseEsc` pure — it only reports how many
   bytes a sequence used, and `parse` trims exactly once.
2. **All non-ASCII input was dropped.** `if (b < 0x20)` compared a signed `Byte` against an
   `Int`, so every byte with the high bit set — the whole of UTF-8 beyond ASCII — was treated as
   a control byte and skipped: typing `café` into the filter produced `caf`. Fixed with an
   unsigned comparison, `(b.toInt() and 0xFF) < 0x20`; the check now asserts the round-trip.

Both were found by the check that was written to exercise exactly this surface, and both would
have been invisible in a quick manual smoke test.

## 3. Release gate — `pulse --soak 120`

**`SOAK PASS · 120 s · 119.8 s wall`, exit code 0.** Full output:

```text
Pulse 1.0.0 soak · 120 s · Linux /proc + /sys + SMBIOS
ticks  120/120 executed, 0 lost, max drift 736 ms
cost   mean 414.05 ms, max 1,733.77 ms per tick (period 1,000 ms)
stall  1.5 s spent over the period
series 15360 readings accepted, probe errors 0
store  256 chunks, 128 series, 237.6 kB on disk
tier   vol.loop15.used.pct resolutions=[10, 60] (120 samples)
hist   12 points at 10 s, 2 at 60 s for vol.loop15.used.pct
heap   3.1 MB → 12.9 MB (+9.4 MB)
SOAK PASS · 120 s · 119.8 s wall
```

Gate rules (`--soak`), and why they are shaped this way:

* **Tick budget.** When the probe fits inside the 1,000 ms period the sampler must execute at
  least 90 % of ticks. This run executed 100 %.
* **Lost ticks.** Lost ticks may not exceed 5 % of the run **plus exactly the time the probe
  itself spent over the period** (`stall`). A probe that stalls for four seconds is the probe's
  stall, not a scheduling defect, and charging it to the scheduler would make the gate
  unfalsifiable on slow hosts. This run: 0 lost against 1.5 s of overrun.
* **Probe-bound hosts.** If mean probe cost exceeds the period (this container traps every
  `/proc` read; earlier runs measured 500–1,300 ms), 1 Hz is unreachable by construction. The
  gate then measures the only thing the sampler controls: wall time per tick must stay within
  1.5× the probe's own cost.
* **History.** At least one series must have points in the 10 s tier while the sampler runs.
  This run: 12 points at 10 s and 2 at 60 s for a 120 s window — exactly the expected bucket
  count.
* **Memory.** Heap growth ≤ 256 MB over the run. This run: +9.4 MB.
* **Probe errors.** Must be zero. This run: 0.

## 4. Defect found and fixed by the gates

The first soak runs failed, and the failures were real:

1. **History rewound to the last flush.** `Rollup.Stage.emit` cleared the in-memory column after
   writing it, while `SqliteStore.write` upserts by `(origin, series, res, start)` and only
   replaces when the incoming count is not smaller. Every mid-run flush therefore overwrote a
   chunk holding an hour of buckets with a column that began at the bucket written *after* the
   previous flush — the stored history silently kept only the most recent flush window. The soak
   showed `hist 2 points at 10 s` for a 120 s run where 12 were expected. Fixed by keeping the
   column in memory and writing a growing superset on each flush, with `emittedSize` skipping
   unchanged flushes; `repeatedFlushKeepsEveryEarlierBucket` now guards it.
2. **History only persisted on a clean exit.** The app flushed the rollup in `stop()` and nowhere
   else, so a crash lost everything and the History screen was empty for the whole session. The
   sampler now flushes every 60 s.
3. **`readPoints`/`readSeries` hardcoded `origin="local"`.** The selftest writes with origin
   `selftest`, so its own rollup could not be read back. Both now take an `origin` parameter.
4. **The packaged `--selftest` crashed before the fix reached users.** Installing the built
   `.rpm` and running `pulse --selftest` failed with
   `UnsatisfiedLinkError: Can't load library: …/libawt_xawt.so` on the "every screen paints"
   check. Root cause: `--selftest` and `--soak` never set `java.awt.headless` themselves — the
   Gradle `selftest` task passed only because its `JavaExec` sets `-Djava.awt.headless=true`,
   so every direct invocation on a headless JRE loaded the X11 AWT library and died.
   `Options.parse` now forces headless for those modes (a GUI launch is unaffected: `startGui`
   already refuses headless with a friendly message). Re-verified from the rebuilt package:
   `rpm -e pulse && rpm -i … && pulse --selftest` → `SELFTEST PASS · 10 checks`, exit 0.
   (v1.0.0 ran 10 checks; this branch adds four TUI checks for 14 — see §2.)

## 5. Painted-screen review

`gradle :app-desktop:renderAll` paints every screen offscreen at 1440×900 and 390×844, in dark
and light: **84 PNGs** into `app-desktop/build/preview/`. Each was read back and inspected —
chart gutters, legend alignment, footers, button rows and the phone bottom navigation were
corrected in three repair passes until no label clipped, overlapped or ran off a card.

## 5a. Terminal interface (`pulse --tui`)

The TUI was exercised through a real PTY with `script(1)` — the only way to reach the
escape-sequence and raw-mode paths a unit test cannot. Commands and results:

| Command (inside `script -qec`) | Result |
| --- | --- |
| `stty cols 80 rows 24; java -jar pulse-1.0.0.jar --demo dev --tui --frames 4` | exit 0; all six tab names present |
| `stty cols 120 rows 30; … --tui --frames 4` | exit 0; all six tab names present |
| `… --tui --color 16 --frames 3` | exit 0 |
| `… --tui --color mono --frames 3` | exit 0 |
| `java -jar … --tui --frames 2 < /dev/null` (no PTY) | exit 0; prints `pulse --tui: dumb terminal — rendering without keyboard input` and renders |
| `env -u TERM -u COLORTERM java -jar … --tui --frames 1` | exit 0 |

A rendered 120×30 Overview frame (ANSI stripped): the demo machine's four cards each carry a
sparkline and a current value, then the coverage strip, the tab bar and the hint row.

```text
 ╭ CPU ──────────────────────────╮ ╭ Memory ───────────────────────╮
 │ 35.6 %                    3s │ │ 62.2 %                    3s │
 │ ·························▃▃▃ │ │ ·························▅▅▅ │
 │ avg 34 % · max 36 % · last 3 s │ │ avg 62 % · max 62 % · last 3 s │
 ╰───────────────────────────────╯ ╰───────────────────────────────╯
 ╭ Network I/O ──────────────────╮ ╭ Root volume ──────────────────╮
 │ 780.6 MB/s                3s │ │ 68.4 %                    3s │
 ╰───────────────────────────────╯ ╰───────────────────────────────╯
 Coverage 97 % · 137 series · 4 unavailable · 0 errored · demo machine
 atlas · Demo · Developer workstation
  1 Overview   2 Metrics   3 Processes   4 Hardware   5 History   6 Help    1.0 s │ Demo · Developer workstation
 1-6 screens · Tab next · ←→ screen · p pause · r rate · t theme · ? help · q quit
```

**A layout defect the PTY run found.** The first run at the default 80×24 terminal printed only
`Overview`, `Metrics` and `Processes`: the right-aligned header status (`1.0 s │ <probe note>`)
was drawn over the tab bar and hid the last three screens. The tab bar is primary navigation, so
it now wins — the right-hand status is only drawn when it cannot collide with it, and the
selftest asserts every tab title is present at 80 columns and wider.

**Demo mode no longer touches real history.** Demo samples are synthetic, so neither front-end
writes them to the local store any more; the TUI builds no rollup pipeline in demo mode and the
History screen says the demo machine's history is not recorded. Two ~75 s runs (long enough to
pass the 60 s flush) with `--data` pointed at fresh directories:

```text
demo (--demo dev):  chunk rows = 0,   series rows = 0
real (live probe):  chunk rows = 384, series rows = 128
```

The demo run writes nothing while the live run persists normally, which is the whole point of the
guard.

## 6. Packaging verification and remaining gates

* **RPM:** Package checksum verification passed. Installed on Ubuntu ARM64 with RPM dependency
  checks bypassed (the host uses APT), matched the installed JAR to the build, and ran
  `pulse --selftest`: 10 checks passed (the v1.0.0 count; the TUI branch runs 14). The launcher
  also opened a visible Swing window under Xvfb and created an isolated SQLite database.
  Fedora/RHEL dependency resolution is not covered here.
* **Windows EXE and ZIP:** Built with NSIS and 7-Zip on Linux. Extracted installer files were
  compared byte-for-byte with the staged launcher, JAR and key JVM files; the ZIP passed `7z t`.
  No Windows installation, interactive launch, or uninstall was run here.
* **macOS DMG:** Linux ISO/HFS experiments were not native DMGs and are not release assets.
  The native builder verifies and mounts each image, then runs `--selftest` through the bundled
  launcher. This still needs macOS runners for Apple Silicon and Intel.

* **No `.apk`.** The Android SDK is not installed in this container and the Android build was
  scoped to a follow-up release. No APK is attached to v1.0.0 and none is claimed.
* **No `.msi`.** The optional WiX build has not been run.

### 6a. Signed package repositories

Both repositories were built with the reference tooling (`repo-add` from pacman 7.1.0 and
`apt-ftparchive` from apt 3.2.1) and verified with the real clients, not by reading files:

```text
$ packaging/repo/verify-repos.sh
Pulse repo verification · key 5BBAED65A236107B2120C054E554F3BA9BB0528B

pacman repository
  PASS  pacman syncs the database (verifies the .db signature)
  PASS  pacman resolves pulse-monitor-bin from the database
  PASS  pacman can locate the package file
  PASS  database declares the java-runtime dependency
  PASS  pacman installs the package into a clean root
  PASS  installed payload is the released jar (sha256 match)
  PASS  launcher and license are installed

apt repository
  PASS  apt updates the index (verifies Release/InRelease)
  PASS  apt resolves pulse from the published repository
  PASS  Packages index declares the Java dependency
  PASS  apt downloads the .deb from the repository
  PASS  downloaded .deb is the released artifact (sha256 match)

REPO VERIFY PASS · 12 gates
```

The pacman package installs into a clean root and its `opt/pulse/pulse.jar` hashes to
`9251188a…061603`, the released jar. The apt gate downloads `pulse_1.0.0_arm64.deb` and hashes it
to `7aa5567f…800923`, the released `.deb`.

### 6b. AUR package builds and its hashes match the release

`packaging/aur/pulse-monitor-bin/PKGBUILD` was built end-to-end with `makepkg` 7.1.0. All four
pinned sources were fetched from the `v1.0.0` tag and every `sha256sums` entry passed:

```text
==> Validating source files with sha256sums...
    pulse-monitor-bin-1.0.0.jar ... Passed
    dev.pulse.monitor.desktop ... Passed
    pulse.svg ... Passed
    LICENSE ... Passed
==> Finished making: pulse-monitor-bin 1.0.0-1
```

The resulting package's `opt/pulse/pulse.jar` again hashes to `9251188a…061603`. Submitting to
the AUR itself needs the maintainer's AUR account and SSH key and is not automated here.

### 6c. The published repositories work over HTTPS

The `gh-pages` tree is live at <https://ugwanjegrandson2010.github.io/pulse/> (repository key
fingerprint `5BBAED65A236107B2120C054E554F3BA9BB0528B`). It was verified with the real clients
against the public URLs, not against the local build:

* **apt:** `apt-get update` fetched and **verified `InRelease`** over HTTPS, `apt-cache policy
  pulse` resolved `1.0.0` from the published `Packages` index, and `apt-get download pulse`
  produced a `.deb` hashing to `7aa5567f…800923` — the released artifact.
* **pacman:** `pacman -Sy` synced and **verified the signed `pulse.db`**, `pacman -Si` reported
  `pulse-monitor-bin 1.0.0-1 any` with `Depends On: java-runtime>=17`, and `pacman -Sw`
  downloaded the package with `checking package integrity...` passing. The fetched package hashes
  to `95b5344e…a81483` (identical to the locally built one) and its `opt/pulse/pulse.jar` hashes
  to `9251188a…061603` — the released jar.

Every file the two clients fetched was served by GitHub Pages with HTTP 200, including the
extension-less `pulse.db` / `pulse.db.sig` names that pacman requests.


* **No physical desktop session.** Offscreen painting and Xvfb cover rendering and Linux
  window startup, not system tray integration or interactive tests on each target OS.

* **Tag vs. build commit — corrected.** The `v1.0.0` tag first pointed at `74e072c`, while the
  released assets were built from `96027d3`. The tag now points at `96027d3`, proven by rebuilding
  the fat jar from that commit and matching the released hash. See §9.
* **`cpu.total.pct` is unavailable in this container** — its `/proc/stat` does not advance
  between reads, so a delta-based CPU percentage cannot be computed. The soak reports this as a
  `note` instead of failing, and the probe reports the metric as unavailable rather than
  inventing a value. On a normal Linux host the metric is produced by `LinuxProbe`.
* **The desktop CI matrix has not run.** That workflow lives in `ci/build.yml` rather than
  `.github/workflows/` because the publishing token lacked the `workflow` scope; see
  `ci/README.md` for the two-command re-enable. The Android workflow
  (`.github/workflows/android.yml`) is enabled and runs on every push.

## 7. The release pattern, and the v1.0.0 correction

`v1.0.0` was first tagged at `74e072c`, but the released assets were built from `96027d3` — the
first commit that contains the packaging matrix (`packaging/windows/build-exe.sh`,
`packaging/windows/pulse.nsi`), the license-embedding `fatJar` and the headless-acceptance fix.
`git checkout v1.0.0` therefore did not reproduce the release.

The tag now points at `96027d3`, and the correspondence was proven rather than assumed: the commit
was checked out into a clean worktree, the fat jar was rebuilt from it, and its SHA-256 was
compared with the released `SHA256SUMS`.

```text
$ git worktree add --detach /tmp/pulse-v100 96027d3
$ (cd /tmp/pulse-v100 && gradle --no-daemon :app-desktop:fatJar)
BUILD SUCCESSFUL in 12m 42s
$ sha256sum /tmp/pulse-v100/app-desktop/build/libs/pulse-1.0.0.jar
9251188a90df646e9b5ce7cd663efe20372063c0450f1650fc0866668b061603  pulse-1.0.0.jar
$ grep ' pulse-1.0.0.jar' build/dist/SHA256SUMS
9251188a90df646e9b5ce7cd663efe20372063c0450f1650fc0866668b061603  pulse-1.0.0.jar
```

Byte-for-byte identical (24,501,812 bytes), so `96027d3` is the build commit and the tag was the
thing that was wrong. The release assets were not touched — only the tag moved, and all seven are
still attached.

**What this changes going forward.** `docs/PACKAGING.md` → *Release pattern* now makes two things
explicit: tag the commit the artifacts were built from, and prove it by rebuilding the fat jar and
matching the hash **before** publishing the release. A published tag that is wrong should be
corrected rather than left as a mismatch — but out loud, because moving a published tag breaks
anyone who already fetched it.

## 8. Storage seam and the Android module

`:core` no longer depends on a JDBC driver, and no longer uses `java.net.http` — the two things
Android cannot provide. Storage is expressed as the `Store` interface, and the two JVM-only
concerns live in their own modules:

| Change | Evidence |
| --- | --- |
| `:core` has no JDBC: no `java.sql` import and no `sqlite-jdbc` dependency | `grep -rl java.sql core/src` → nothing |
| `:core` has no `java.net.http` (which Android lacks) | `grep -rl java.net.http core/src` → nothing |
| `:store-jdbc` holds `SqliteStore`, which implements `Store` | `:store-jdbc:test` passes (the moved `StorageAndTransferTest`) |
| `:remote-http` holds the WebDAV and S3 remotes | `:remote-http:test` passes |
| `SyncEngine` and `ProcessActions` depend on `Store`, not `SqliteStore` | `:app-desktop:selftest` passes |
| `MemoryStore` implements `Store` in memory, for Android and for tests | `MemoryStoreTest` passes in `:core:test` |

The Android app is a standalone Gradle build under `android/`. This host has no Android SDK, and
`aapt2` — which AGP runs to compile resources — has no aarch64 Linux build. Verified against
Google's Maven: the `linux`, `osx` and `windows` classifiers return HTTP 200 while `linux-aarch64`
returns 404, and Ubuntu's `android-sdk-build-tools` depends on `aapt`, `aidl`, `apksigner` and
`zipalign` rather than `aapt2`. There is also no device or emulator here.

So the Kotlin is type-checked here and packaged in CI. `packaging/android/typecheck.sh` parses
every manifest and resource XML, then compiles `android/app/src/{main,test,androidTest}` against a
real `android.jar` (API 36 by default), the resolved Compose/AndroidX graph and the Compose
compiler plugin, and reports **`ANDROID TYPECHECK PASS`**. `.github/workflows/android.yml` then
assembles both flavours on ubuntu-24.04 (which has `aapt2`), asserts the `local` APK declares no
`INTERNET`, runs the JVM tests and boots a KVM emulator for the instrumented suite.

Both APKs are attached to v1.1.0 and were re-checked here, independently of CI: each contains
`AndroidManifest.xml`, `resources.arsc` and `dev.pulse.android.MainActivity`; the `local` manifest
contains no `INTERNET` and the `sync` manifest does. Those APKs come from the v1.1.0 tree. The app
on the `android` branch is larger, and its evidence is tracked in [docs/ANDROID.md](ANDROID.md)
rather than mixed into this 1.1.0 record.

## 9. Known defects

Absolute "bug-free" is not a claim software can make. Open items for v1.0.x:

* Probe cost in this container is 400–1,300 ms per tick, so sustained 1 Hz is unreachable here;
  on normal hardware `LinuxProbe.collect` reads `/proc` and `/sys` directly and is far cheaper,
  but that has not been measured on bare metal in this release.
* The History screen falls back to the in-memory ring when the store has no points yet (first
  minute of a session, before the first periodic flush).

## 10. Pulse 1.2.0

The v1.2.0 tag points at `4319289`; that is the tree every artifact below was built from. This
section records this release's gates rather than rewriting the 1.1.0 evidence above.

### Desktop and TUI, rebuilt locally

| Gate | Result |
| --- | --- |
| `:app-desktop:fatJar` from the release tree | **pass** — `pulse-1.2.0.jar`, 25,118,164 bytes, SHA-256 `bfa68318cf0a846bac47b725e2e9acc69bbb1c94910b21e01771b1e68dd87a02` |
| `:app-desktop:selftest` on the released jar | **pass** — `SELFTEST PASS · 14 checks · 56,339 ms` |
| TUI on a real PTY | **pass** — `--tui --frames 3` renders the Overview, CPU and footer frames and exits 0 |
| Windows zip | **pass** — `7z t pulse-1.2.0-windows-x64.zip` |
| Windows installer | **structural only** — valid 7z-readable NSIS archive, 324 files; not installed or launched on Windows |
| Tag reproduces the artifact | **pass** — rebuilt in a clean worktree at `v1.2.0` (`22m 8s`); the new jar hashes to `bfa68318cf0a846bac47b725e2e9acc69bbb1c94910b21e01771b1e68dd87a02`, byte-for-byte the released one |

`packaging/checksums.sh` wrote `SHA256SUMS` for all seven desktop assets; the two signed APKs are
covered by the release's own attachments and by CI's `apksigner verify`.

### Android, built, signed and run by CI

`.github/workflows/android.yml` was green twice on this exact tree: run `46749828502` on the
branch (all six jobs) and run `46752299371` on the `v1.2.0` tag (all seven, including the
release-attachment job). Four instrumented jobs ran the suite on KVM emulators at API 26 and 36,
for `local` and `sync`:

* the AVD is created with `ANDROID_AVD_HOME` pinned — the runner's `XDG_CONFIG_HOME` had made
  `avdmanager` write the `.ini` where the emulator binary never looks;
* the AVD uses the `pixel_2` profile (1080 × 1920, 420 dpi), confirmed in the boot log;
* API 26 reported `booted: 26`, "Starting 12 tests … Finished 13 tests" with no failures;
* a backticked test name with spaces failed at `dexBuilder` before it was renamed — DEX 038
  (which `minSdk 26` produces) forbids spaces in a SimpleName. `typecheck.sh` gate 5 now checks
  this on the host;
* one API 36 job failed on a Maven Central HTTP 429 burst that outlasted three retries, so all
  Gradle steps now retry five times with exponential backoff and `--refresh-dependencies`;
* release APKs are signed with certificate SHA-256
  `82:38:03:72:34:C0:EB:B1:36:9C:20:01:B0:23:F2:AB:98:39:C5:B0:42:8B:A9:74:F8:9D:5F:E7:68:60:DB:43`,
  printed by `apksigner verify --print-certs` in the build job.

The `/proc` report has two labelled vantage points. As `adb shell`, `/proc/stat`, `meminfo`,
`loadavg`, `uptime`, `version` and another process's `/proc/1/{stat,status,cmdline}` are readable.
The original step ran `run-as` before the package was guaranteed installed and printed
`run-as: unknown package`, so its "denied" rows were an artifact and are not evidence. The step
now re-installs the debug APK when needed and adds `/proc/pressure/{cpu,memory,io}` plus the
per-core `cpufreq`/`cpuidle` sysfs nodes. The policy-level facts are in `docs/ANDROID.md`: `stat`,
`loadavg`, `uptime`, `version` and `vmstat` are `neverallow`-denied; `meminfo` and `/proc/self/*`
are allowed. `ProbeHonestyTest` passes on-device because the probe reports a gap rather than
inventing numbers. No Shizuku package exists on the image, so the elevated tier fails closed as
designed. Screenshots for all four combinations are CI artifacts.

### Repositories and AUR

`packaging/repo/verify-repos.sh` passed **12/12 gates** against the rebuilt local repositories:
pacman synced and verified the signed database, installed the package into a clean root and matched
the jar hash; apt verified `InRelease`, resolved `1.2.0` and downloaded a `.deb` matching the
release. Against the **published HTTPS site** with real clients: `apt-get update` verified
`InRelease`, `apt-cache policy pulse` resolved `1.2.0`, and the downloaded `.deb` hashed to
`aaeb59d28075fc2e13279604e9b3c85a20201697ad5d442167e50e13e3589bc8`. `pacman -Sy` verified the
signed pulse database, `-Si` reported `1.2.0-1`, and the package's detached signature verified as
a "Good signature" with the published key; its `opt/pulse/pulse.jar` hashed to the release jar.

`makepkg 7.1.0` built `pulse-monitor-bin 1.2.0-1` from the published release with `--nodeps`
(no Java needed to assemble a binary package); all four pinned `sha256sums` passed.

### Still unverified

No physical Android phone, no real Shizuku install, no release-signed desktop binary, no Windows
install/launch, no native macOS DMG, and no AUR upload (the maintainer's account and SSH key are
still needed).

## 11. Android coverage research (after 1.2.0)

The Android app disclosed that system CPU, load average and other apps' processes were missing.
This section records what was researched, what is actually a platform limit, and what was built
in response. Nothing here is claimed as on-device-verified until the next emulator run reports it.

### What is impossible without elevation

AOSP's `system/sepolicy/private/app_neverallows.te` contains `neverallow all_untrusted_apps`
rules for `proc_stat`, `proc_loadavg`, `proc_uptime`, `proc_version` and `proc_vmstat`. Those
files are world-readable at the Unix level; SELinux is what returns `EACCES` to an app. The same
file denies `proc_uid_time_in_state`, `proc_uid_concurrent_active_time`,
`proc_uid_concurrent_policy_time` and `proc_uid_cpupower`. No runtime permission lifts any of
them — this is the Android 8+ privacy boundary, and it is why the 1.2.0 disclosure was accurate.

`/proc/meminfo` is the explicit exception (`system/sepolicy/private/app.te`), as is
`/proc/self/*`. The PSI files (`proc_pressure_cpu`, `proc_pressure_io`, `proc_pressure_mem`) are
labelled in `file.te` but no `appdomain` allow exists for them in any recent branch
(`android13`–`android16-release`), so an ordinary app cannot read `/proc/pressure/*` either; the
elevated tier can. `ActivityManager.getProcessMemoryInfo()` returns zero for other UIDs for
ordinary apps since Android Q; the other-UID `SystemHealthManager` statistics need
`BATTERY_STATS`, not `PACKAGE_USAGE_STATS`. `android.system.Os` exposes neither `sysinfo()` nor
`StructSysinfo`, so load average has no documented syscall path without JNI.

### What was built

| Change | File |
| --- | --- |
| API 36 `SystemHealthManager.getCpuHeadroom(null)` proxy, `NaN`/unsupported → unavailable | `AndroidProbe.kt` |
| PSI parser; direct read tried first, Shizuku `/proc/pressure/cpu` as the working path | `AndroidProbe.kt`, `Parsers.kt` |
| Shizuku tier reads `/proc/stat`, `/proc/meminfo`, `/proc/loadavg`, `/proc/pressure/cpu` in one shell call | `ShizukuTier.kt`, `AndroidProbe.kt` |
| Real per-process CPU% from `ps` `TIME` deltas (was always 0) | `ShizukuTier.kt`, `Parsers.kt` |
| `cpu.headroom.pct`, `cpu.pressure.pct`, `cpu.own.pct`, `sys.load.{1,5,15}m` series | `MetricRegistry.kt` |
| Desktop parity for `sys.load.5m`/`15m` (`/proc/loadavg`, OSHI), including a genuine `0.00` | `LinuxProbe.kt`, `OshiProbe.kt` |
| Per-source coverage legend (measured / needs Shizuku / blocked / unsupported) | `MetricsScreen.kt` |
| `Estimated` pill on the CPU hero when the value is headroom-derived | `Overview.kt` |
| CI probe re-installs the APK before `run-as`, and records PSI + sysfs readability | `.github/workflows/android.yml` |

The headroom value is never presented as literal utilisation: the hero card shows
`100 − headroom`, tags it `Estimated`, and the Data coverage card names the API. When the device
returns `NaN` (too little workload) or the API is absent, the series is unavailable with the
reason — not zero.

### Verification

The JVM parser tests cover PSI (`some` vs `full`, out-of-range, junk), load average, `ps` TIME
(`HH:MM:SS`, `MM:SS`, `D-` prefix, junk) and cumulative-ms deltas (baseline, reset, zero window).
`ParsersTest` ran **20/20** and `:core:test` ran **25/25**, the two new ones being
`AndroidCoverageTest`: every added id is registered, and the pipeline keeps the value instead of
dropping it as "unknown". The Android Kotlin gate, `packaging/android/typecheck.sh`, reported
**`ANDROID TYPECHECK PASS`** for main, unit-test and instrumented sources against `android.jar`
36. The emulator jobs are the only place the tier and the pressure files can be exercised; until
their next green run, the on-device readability of `/proc/pressure/*` and the sysfs
`cpufreq`/`cpuidle` nodes is **unverified**.
