# CI definitions

`build.yml` is a complete GitHub Actions workflow: core tests, the headless
acceptance harness, the 84-frame preview render, the fat jar, and the Linux
`.deb` / tarball artifacts.

It lives here rather than in `.github/workflows/` because the repository was
first pushed with a token that carries `repo` but not `workflow` scope, and
GitHub rejects any push that creates or edits a workflow file without it. The
content is unchanged; enabling CI is a two-command move:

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
| `windows` | windows-2022 | `.msi` via `packaging/windows/build-msi.ps1` |
| `macos` | macos-14 | `.dmg` via `packaging/macos/build-dmg.sh` |
| `release` | ubuntu-24.04 | collects artifacts on a `v*` tag |

Android is intentionally absent: the Android module is not part of v1.0.0.
