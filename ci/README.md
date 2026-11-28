# CI definitions

`build.yml` is a complete GitHub Actions workflow: core tests, the headless
acceptance harness, the 84-frame preview render, the fat jar, and the Linux
`.deb` / tarball artifacts.

It lives here rather than in `.github/workflows/` because the repository was
first pushed with a token that carries `repo` but not `workflow` scope, and
GitHub rejects any push that creates or edits a workflow file without it. The
workflow can be enabled with:

```sh
mkdir -p .github/workflows
git mv ci/build.yml .github/workflows/build.yml
git commit -m "ci: enable the build workflow" && git push
```

Do that with a token that has `workflow` scope (`gh auth refresh -s workflow`),
or paste the file into the Actions tab in the web UI.

## What the workflow does

| Job | Runner | Produces |
| --- | --- | --- |
| `test` | ubuntu-24.04 | core tests, selftest, preview PNGs, fat jar |
| `linux-packages` | ubuntu-24.04 | `.tar.gz`, `.deb`, `SHA256SUMS` |
| `rpm` | fedora container | `.rpm` (requires `rpmbuild`) |
| `windows-package` | ubuntu-24.04 | Cross-builds the EXE and portable ZIP |
| `windows` | windows-2022 | Silent install, Start-menu shortcut, installed and portable selftests, uninstall |
| `macos` | macos-15 and macos-15-intel | Native DMGs, each mounted and tested with its bundled launcher |
| `release` | ubuntu-24.04 | collects artifacts on a `v*` tag |

Android is intentionally absent from `build.yml`: the Android app is a separate standalone build
under `android/`, and `android.yml` (also parked here) builds it on a runner that has the SDK.
Neither file is part of the root Gradle build.

## The Android workflow

`android.yml` builds both flavours and proves the `local` one is private.

| Job | Runner | Produces |
| --- | --- | --- |
| `android` | ubuntu-24.04 | `localDebug` and `syncDebug` APKs, plus a check that the `local` APK declares no permissions |

Enable it the same way:

```sh
mkdir -p .github/workflows
git mv ci/android.yml .github/workflows/android.yml
git commit -m "ci: enable the android workflow" && git push
```

The first run is expected to find compile errors: the module has never been through a compiler.
Fixing them is the point of the workflow. See `docs/ANDROID.md` for why it cannot be built in
this repository's own container.
