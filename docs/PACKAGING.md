# Packaging and publishing

How a Pulse release becomes something a user can install: the artifact matrix, the signed
package repositories, and the exact commands that verify each step. Every claim in this file is
reproducible from a tagged tree; nothing is published that this repository cannot build.

## Artifact matrix

`packaging/build-all.sh` drives the whole matrix. Each builder writes into `build/dist/`, and
`packaging/checksums.sh` writes `SHA256SUMS` last.

| Artifact | Builder | Needs | Verified here by |
| --- | --- | --- | --- |
| `pulse-<ver>.jar` | `:app-desktop:fatJar` | JDK 17 | selftest, `java -jar` |
| `pulse-<ver>-linux-<arch>.tar.gz` | `packaging/linux/build-tarball.sh` | JDK 17 | launcher runs `--selftest` |
| `pulse_<ver>_<arch>.deb` | `packaging/linux/build-deb.sh` | `dpkg-deb` | `dpkg-deb -e`, apt repo gate |
| `pulse-<ver>-1.noarch.rpm` | `packaging/linux/build-rpm.sh` | `rpmbuild` | `rpm -i`, `pulse --selftest` |
| `Pulse-<ver>-windows-x64.exe` | `packaging/windows/build-exe.sh` | NSIS, 7-Zip, Temurin JRE | structural only — see below |
| `pulse-<ver>-windows-x64.zip` | `packaging/windows/build-exe.sh` | 7-Zip, Temurin JRE | `7z t`, structural only |
| `pulse-<ver>-<arch>.dmg` | `packaging/macos/build-dmg.sh` | macOS | **not built here** (Darwin-only) |

The Windows `.exe` and `.zip` are not code-signed. The `.dmg` builder is Darwin-only and has not
run in this container, so no DMG is claimed.

## The signing key

Both repositories are signed with one RSA-3072 key.

```sh
packaging/repo/make-key.sh          # once per publishing machine; never overwrites
```

The private key lives in `build/repo-key/` (git-ignored, mode 700). Only the public half is
published, at `key/pulse-repo.asc`, together with its fingerprint in `key/fingerprint.txt`.

## Building the repositories

```sh
packaging/repo/build-arch-repo.sh   # pulse-monitor-bin + repo-add --sign
packaging/repo/build-apt-repo.sh    # apt-ftparchive + gpg
```

* **Arch** — `build-arch-repo.sh` assembles the `arch=any` package around the released jar
  (`.PKGINFO`, `.BUILDINFO`, `.MTREE`, then `bsdtar --zstd`), signs it, and hands it to
  `repo-add --sign`, the reference tool an Arch mirror uses. Output: `pulse.db.tar.gz`,
  `pulse.files.tar.gz` and their signatures, plus the extension-less `pulse.db` / `pulse.files`
  names that pacman asks for. The repository is named `pulse` so users write a `[pulse]` section.
* **Debian/Ubuntu** — `build-apt-repo.sh` copies each `.deb` into a `pool/`, runs
  `apt-ftparchive packages` per architecture, `apt-ftparchive release` for the `Release` index,
  then signs it twice (`Release.gpg` detached and `InRelease` clearsigned) — what apt accepts.

Only architectures whose `.deb` exists in `build/dist` are published, so the repository never
advertises a package it cannot serve.

## Verifying the repositories

```sh
packaging/repo/verify-repos.sh
```

This is the gate, and it uses the real clients rather than inspecting files:

| Client | Gate |
| --- | --- |
| pacman | `-Sy` syncs the database **and verifies the `.db` signature** |
| pacman | `-Si` resolves `pulse-monitor-bin` from the database |
| pacman | `-Sp` locates the package file |
| pacman | the database declares `java-runtime>=17` |
| pacman | `-U` installs into a clean root |
| pacman | the installed `opt/pulse/pulse.jar` **sha256 matches the released jar** |
| pacman | the launcher and `LICENSE` are installed |
| apt | `apt-get update` verifies `Release`/`InRelease` |
| apt | `apt-cache policy pulse` resolves the package from the repository |
| apt | the `Packages` index declares the Java dependency |
| apt | `apt-get download pulse` fetches the `.deb` |
| apt | the downloaded `.deb` **sha256 matches the released artifact** |

`--assume-installed java-runtime=17` stands in for the JDK a real Arch box has; without it pacman
is right to refuse the transaction, and the gate would be measuring an empty test root.

The same gates can be pointed at the published URLs by setting the apt `deb` line and the pacman
`Server` to `https://ugwanjegrandson2010.github.io/pulse/…`; `docs/TEST-EVIDENCE.md` §6c records
that run against the live site.

## Publishing

```sh
packaging/repo/publish-pages.sh
```

Builds both repositories, assembles `build/pages/` (repositories, public key, install page,
`.nojekyll`) and force-pushes it to the `gh-pages` branch. GitHub Pages serves it at
<https://ugwanjegrandson2010.github.io/pulse/>. The extension-less pacman database names are
published as real copies, because a static host does not resolve symlinks.

## Arch User Repository

`packaging/aur/pulse-monitor-bin/` holds the `PKGBUILD` and `.SRCINFO` for a `-bin` package that
installs the released jar. `pkgver` and every `sha256sums` entry are pinned to the release, so
the build is reproducible and the download is checked.

```sh
cd packaging/aur/pulse-monitor-bin
makepkg -si
```

Submitting to the AUR requires the maintainer's AUR account and SSH key; that step is not
automated here. Until then, the package builds locally with `makepkg` (verified — see
`docs/TEST-EVIDENCE.md`).

## Release pattern

A release tag must point at the commit its artifacts were built from. Otherwise
`git checkout <tag>` does not reproduce the release, and nobody — including us — can re-verify it
later. v1.0.0 initially got this wrong; the correction and its proof are in
`docs/TEST-EVIDENCE.md` §9.

1. `PULSE_VERSION=<ver> packaging/build-all.sh` → all artifacts in `build/dist/`.
2. `packaging/checksums.sh` → `SHA256SUMS`.
3. `gradle :core:test :app-desktop:selftest` and `pulse --soak <n>` on the built jar.
4. `packaging/repo/build-arch-repo.sh && packaging/repo/build-apt-repo.sh`.
5. `packaging/repo/verify-repos.sh` → `REPO VERIFY PASS`.
6. `packaging/repo/publish-pages.sh`.
7. Commit the tree the artifacts were built from, then tag **that commit**:
   `git tag -a v<ver> -m "Pulse <ver>"`.
8. **Prove the tag reproduces the release before publishing it.** In a clean worktree at the tag,
   rebuild the fat jar and compare its SHA-256 with `build/dist/SHA256SUMS`:

   ```sh
   git worktree add --detach /tmp/pulse-verify v<ver>
   (cd /tmp/pulse-verify && gradle --no-daemon :app-desktop:fatJar)
   sha256sum /tmp/pulse-verify/app-desktop/build/libs/pulse-<ver>.jar
   grep ' pulse-<ver>.jar' build/dist/SHA256SUMS
   git worktree remove --force /tmp/pulse-verify
   ```

   The fat jar is built reproducibly (`isPreserveFileTimestamps = false`,
   `isReproducibleFileOrder = true`), so the two hashes must match. If they differ, the tag is
   wrong, not the artifact.
9. Attach every artifact and `SHA256SUMS` to the GitHub release for that tag.

If a tag has already been published and is wrong, correct it rather than leaving the mismatch —
but say so out loud, because moving a published tag breaks anyone who already fetched it.
