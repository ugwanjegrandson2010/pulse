# Pulse TUI — design

`pulse --tui` is Pulse's headless terminal interface: the same probes, the same store, the same
honesty rules as the desktop app, rendered as a full-screen terminal UI. It is what an operator
gets over SSH, in a container, or on a server with no display at all.

## Principles

* **Same data, same honesty.** The TUI reads through `MonitorPipeline` and `SqliteStore` exactly
  like the desktop. A series the probe cannot measure shows `n/a` with the reason — never zero.
* **No display, no AWT.** `--tui` forces `java.awt.headless=true` and touches no Swing/AWT class.
  On a machine without `DISPLAY`, plain `pulse` falls back to the TUI automatically.
* **Graceful degradation.** Color depth is detected (truecolor → 256 → 16 → mono/`NO_COLOR`)
  and overridable with `--color`. `TERM=dumb` renders a readable mono frame. Terminals smaller
  than 60×18 get an honest "too small" frame instead of broken layout.
* **Pure rendering.** `TuiRender.render(view): FrameBuf` is a pure function of an immutable
  `TuiView`. The selftest drives it at several terminal sizes without a terminal attached.

## Architecture

```
Tui.kt       event loop: terminal lifecycle (JLine), 1 Hz sampler thread, input, draw
TuiState.kt  mutable state + immutable TuiView snapshots; key → action mapping
TuiRender.kt FrameBuf cell grid, palette, screens (overview, metrics, processes,
             hardware, history, help)
TuiKeys.kt   byte-stream key decoder (escape sequences, UTF-8) — unit-testable
```

Dependency: **JLine 3.30.17** (`jline-terminal`, `jline-terminal-jna`), Apache-2.0 — terminal
raw mode, size/signals, Windows console support only. Rendering, layout, colors and key
decoding are Pulse's own code.

The decoder keeps one invariant: `KeyDecoder.parseEsc` never mutates the pending buffer, it only
reports how many bytes a sequence consumed, and `parse` trims exactly once. A first version let
`parseEsc` consume the `ESC` itself *and* return a count, so a lone `Esc` was consumed twice and
threw `IllegalArgumentException: 1 > 0`; the selftest caught it (`TUI key decoder handles
arrows, split escapes and UTF-8`) and it is now guarded.

## Interaction

| Key | Action |
| --- | --- |
| `1`–`6`, `Tab` / `Shift-Tab` | switch screen (Overview, Metrics, Processes, Hardware, History, Help) |
| `↑` `↓` `PgUp` `PgDn` | move selection / scroll |
| `←` `→` | screen-local: cycle history series, process sort |
| `/` | filter processes (type, `Enter` apply, `Esc` cancel) |
| `k` | end selected process (confirm `y`/`n`, refuses pid 1 and self) |
| `c m i n` | sort by cpu / memory / pid / name |
| `p` pause · `r` sample rate · `t` theme · `q` / `Ctrl-C` quit |

## Verification

* `pulse --selftest` gained TUI checks: every screen at four terminal sizes, the key decoder,
  honest gap rendering, process sort/filter logic.
* `pulse --tui --frames N` renders N frames on a real terminal and exits 0 — used by the PTY
  scenario (`script -qec`) which asserts on captured output.
* Windows and macOS paths are compiled and use JLine's portable layer; they are not executed
  on this host (documented honestly in TEST-EVIDENCE).
