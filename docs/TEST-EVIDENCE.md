# Test evidence — Pulse 1.0.0

Everything below was executed in this repository's build container (Ubuntu 26.04, aarch64,
JDK 17.0.21, 4 cores, ~3.8 GB RAM, no display) against the tree that was tagged `v1.0.0`.
Nothing here is quoted from a run that did not happen, and no artifact is claimed that was not
produced on this host.

## 1. Unit and property tests — `:core:test`

**23 / 23 passed.** Areas covered: ring buffer and down-sampling, rate meters across sleep,
rollup bucket weighting and chunk padding, axis scaling, alert windows and hysteresis, insight
evidence rules, SQLite round-trip and merge, retention pruning, origin namespacing between
devices, folder remote push/pull, encrypted bundle round-trip and wrong-key rejection, segment
tamper detection, zip-slip rejection, and formatting (every number carries a unit and a NBSP).

Notable regression test added in this release, `repeatedFlushKeepsEveryEarlierBucket`:

```text
MetricsTest > repeatedFlushKeepsEveryEarlierBucket() PASSED
```

It exists because the soak run below found a real defect — see §4.

## 2. Headless acceptance — `:app-desktop:selftest`

**10 / 10 checks passed** (`SELFTEST PASS · 10 checks`):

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

## 5. Painted-screen review

`gradle :app-desktop:renderAll` paints every screen offscreen at 1440×900 and 390×844, in dark
and light: **84 PNGs** into `app-desktop/build/preview/`. Each was read back and inspected —
chart gutters, legend alignment, footers, button rows and the phone bottom navigation were
corrected in three repair passes until no label clipped, overlapped or ran off a card.

## 6. What was *not* run here

Stated plainly, because a release note that hides this is worthless:

* **No `.apk`.** The Android SDK is not installed in this container and the Android build was
  scoped to a follow-up release. No APK is attached to v1.0.0 and none is claimed.
* **No `.msi` / `.exe`, no `.dmg`.** Those need Windows and macOS runners. The scripts
  (`packaging/windows/build-msi.ps1`, `packaging/macos/build-dmg.sh`) and the CI jobs exist but
  have not been executed by this container.
* **No `.rpm`.** `rpmbuild` is absent here; `packaging/linux/pulse.spec` and the CI `rpm` job
  exist and are untested on this host.
* **No GUI session.** There is no display, so window chrome, tray behaviour and live interaction
  were verified through offscreen painting and the selftest, not by a human clicking.
* **`cpu.total.pct` is unavailable in this container** — its `/proc/stat` does not advance
  between reads, so a delta-based CPU percentage cannot be computed. The soak reports this as a
  `note` instead of failing, and the probe reports the metric as unavailable rather than
  inventing a value. On a normal Linux host the metric is produced by `LinuxProbe`.
* **CI has not run.** The GitHub Actions workflow lives in `ci/build.yml` rather than
  `.github/workflows/` because the publishing token lacks the `workflow` scope; see
  `ci/README.md` for the two-command re-enable.

## 7. Known defects

Absolute "bug-free" is not a claim software can make. Open items for v1.0.x:

* Probe cost in this container is 400–1,300 ms per tick, so sustained 1 Hz is unreachable here;
  on normal hardware `LinuxProbe.collect` reads `/proc` and `/sys` directly and is far cheaper,
  but that has not been measured on bare metal in this release.
* The History screen falls back to the in-memory ring when the store has no points yet (first
  minute of a session, before the first periodic flush).
* `rpmbuild`, `jpackage --type msi` and `jpackage --type dmg` remain unexercised (§6).
