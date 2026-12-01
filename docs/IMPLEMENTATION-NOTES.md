# Implementation notes

This file records the decisions that shaped v1.0.0, including the ones that deviate from the
original plan. It exists so a later maintainer does not have to reconstruct intent from code.

## 1. Desktop UI: Java2D/Swing instead of Compose Multiplatform

The plan named Kotlin Multiplatform + Compose Multiplatform as the UI stack. v1.0.0 ships a Java2D
UI painted inside a single Swing panel.

**Why.** The build and verification environment for this release is a headless Linux aarch64
container with a ~3.8 GB memory ceiling and no X server or Xvfb. Compose Desktop needs a display
(or a virtual one) to render, and the Compose toolchain plus Skiko would have consumed most of the
remaining memory alongside the Kotlin compiler and Gradle. Java2D can paint to a `BufferedImage`
with `java.awt.headless=true`, which made it possible to render all 17 screens at both target sizes,
in both themes, and inspect the actual pixels after every layout change.

**What this costs.**

- No declarative state diffing; `Shell` computes geometry from the size it is handed on every paint.
- Motion is limited to the transitions the painter implements; there is no Compose animation runtime.
- Accessibility relies on the Swing panel plus keyboard navigation, not the Compose semantics tree.

**What it does not cost.** The model, probes, pipeline, store, alert engine and transfer layer are
plain Kotlin in `:core` and `:platform-desktop`. They know nothing about Java2D. A Compose front end
can be added later, consuming the same `Snapshot`, `AppState` shape and series IDs, without touching
the measurement path.

**Rule for the next release.** If Compose is adopted, it must be verified in CI with a real or
virtual display. Do not claim Compose parity from headless PNGs alone.

## 2. Probes

| Platform | Probe | Notes |
| --- | --- | --- |
| Linux | `LinuxProbe` | Dependency-free: `/proc/stat`, `/proc/meminfo`, `/proc/diskstats`, `/proc/net/dev`, `/sys/class/hwmon`, `/sys/class/power_supply`, `/sys/block`, DMI tables, `nvidia-smi` when present. |
| Windows, macOS | `OshiProbe` | OSHI 6.6.5. Used for OS, hardware, file stores, network interfaces, sensors, processes. |
| Any | `DemoProbe` + `SyntheticMachine` | Deterministic scenarios with realistic correlations (load raises temperature, network bursts raise CPU). Used by previews, selftests and demos. |
| Any | `EmptyProbe` | Answers "unavailable" honestly. Exists so the unavailable path is testable and never renders a fabricated zero. |

Selection happens in `DesktopProbes.create()`: Linux prefers `LinuxProbe`, everything else uses
`OshiProbe`, and a probe that throws during construction falls back to `EmptyProbe` with a note in
Diagnostics.

**Not shipped:** the signed privileged helper (T1). It is designed in the plan but v1.0.0 has no
installer-signed service. Values that need it are marked unavailable.

## 3. Metric contract

- Series IDs are stable strings (`cpu.total.pct`, `mem.used.bytes`, `net.eth0.rx.rate`, ...). The
  catalog in the plan is authoritative; code does not invent IDs at paint time.
- A reading is `Reading(value: Double?, state: MetricState)`. `null` + `Unavailable` is a first-class
  answer. Nothing substitutes `0.0`.
- Rates are computed from monotonic counters with a guarded delta. Counter resets produce no sample
  rather than a spike.
- Units are formatted through `Format`, which always places a typographic no-break space before the
  symbol (`12.4 GB`, `42 %`, `3.4 GHz`). Tests assert the NBSP.

## 4. Storage and retention

`SqliteStore` uses a single connection guarded by a lock, WAL mode, and a small schema:

- `chunk` — one row per `(origin, series, resolution, start)`; a flush replaces the row only when
  the incoming column is not shorter, so a later flush can only ever widen what is stored.
- `series` — series dictionary.
- `setting` — key/value.
- `action_log` — every process action attempt.

`RollupPipeline` writes 10 s, 60 s and 900 s tiers. Retention is enforced by `prune(nowSec)`;
the UI shows the tiers on the History screen instead of hiding them behind a number.

Each tier stores its buckets in a 256-wide column that starts at an epoch-aligned boundary
(`floor(start / (res × 256)) × res × 256`). The bucket keeps its real index inside that window and
the slots before it are filled with `NaN`. Without the padding, the first bucket of a chunk was
recorded at index 0 — that is, at the window boundary rather than at the second it was measured —
so a 900 s chunk opened at 14:07 for a window that began at 12:00 would read back every point two
hours early, and a query for the last hour would miss it entirely. Readers skip `NaN`, and
`SegmentCodec` carries the padding across devices unchanged. The selftest asserts all three tiers
are queryable, which is what caught this.

The column is deliberately **not** cleared after a write. `emit` hands the whole accumulated column
to the sink and leaves it in memory, and `emittedSize` skips a flush that has nothing new; clearing
it would make every flush destructive, because the store replaces the row for that window and a
second flush would overwrite an hour of buckets with a column that only starts at the bucket
written after the first flush. That defect was found by `pulse --soak`, which asked for 12 points
of 10 s history in a 120 s run and got 2; `repeatedFlushKeepsEveryEarlierBucket` now guards it.
The sampler flushes every 60 s (and on shutdown), so history is readable during a session and
survives a crash rather than existing only after a clean exit.

## 5. Transfer, backup, sync

One format, three transports, as planned:

- `.pseg` is an immutable segment (84-byte header, CRC, optional GCM).
- `.pulsez` is a zip container of segments plus `manifest.json`; encrypted bundles carry the
  `PULSEZ1` marker and a PBKDF2-SHA256 derived key.
- Import is idempotent because segments are content-addressed.
- `FolderRemote` implements the `RemoteStore` contract for local folder and mounted-drive sync.
  WebDAV/S3-compatible clients implement the same three calls; the engine is transport-agnostic.
- `origin` is part of the key. Cross-device data is displayed per device, never averaged.

The v1.0.0 UI exposes folder backup, export and folder-based sync. A remote endpoint field exists
for user-owned WebDAV/S3 URLs; the HTTP transport is the next increment and is not claimed as
working in this release.

## 6. Process actions

`ProcessActions` is deliberately conservative:

1. Refuse PID <= 1.
2. Refuse Pulse's own PID.
3. Verify pid **and** start time before signalling, so a recycled pid is never hit.
4. SIGTERM first, then SIGKILL after 1.5 s for `END`.
5. Log every attempt (success or failure) to `action_log` before returning to the UI.
6. Never escalate silently: permission failures set `needsElevation` and the UI says so.

## 7. UI system

- **Obsidian Glass tokens** live in `theme/Theme.kt`: base, raised, sunken, glass tints, border,
  highlight, text primary/secondary/tertiary/disabled, accents, semantic colours, shadow.
- Glass is painted as a translucent rounded rectangle with a 1 px top highlight, a soft outer
  shadow and an optional accent hairline. It is drawn by `Draw.glass`, not per screen, so the recipe
  cannot drift.
- Type scale is Inter for display and JetBrains Mono for numbers, loaded from the bundled TTFs with
  a classpath fallback and a logical-font fallback if the assets are absent.
- Every interactive region is registered through `Screens.hit` / `Shell.hit`, which drives hit
  testing, tooltips and the hand cursor from one box. This is how a headless paint can still prove
  that a control exists at a given rectangle.
- The command palette is a first-class surface (`Ctrl/Cmd+K`), not a hidden extra.

## 8. Known gaps in v1.0.0

- The RPM was installed and tested on Linux ARM64. Windows packages were checked on Linux;
  Windows installation and native macOS packaging still need their target operating systems.
- Android is a standalone build in `android/` (not part of the root Gradle build). It declares two
  flavours — `local` with no `INTERNET` permission and `sync` with it — and reuses `:core` through
  the `Store` contract. Its Kotlin type-checks on any host (`packaging/android/typecheck.sh`),
  and CI builds and signs both APKs — this host has no `aapt2` for aarch64. The v1.2.0 APKs were
  installed and tested on emulators at API 26 and 36; see `docs/ANDROID.md` for exactly what was
  and was not proven.
- The HTTP remote store implementation is defined by the interface but not wired into the UI.
- Some Linux sensors need root or a helper; they render as unavailable.
- Motion is frame-synchronous rather than spring-based; beauty is carried by layout, colour and
  typography, not by animation.
