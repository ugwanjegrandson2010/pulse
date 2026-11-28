#!/usr/bin/env bash
# Assembles the GitHub Pages tree (the signed apt and pacman repositories, the public key and
# the install page) and publishes it to the gh-pages branch.
#
#   packaging/repo/publish-pages.sh            # build the repos, then publish
#   PULSE_SKIP_BUILD=1 packaging/repo/publish-pages.sh   # publish what is already built
#
# The private signing key lives in build/repo-key, which is git-ignored; only the public half
# is ever copied into the published tree.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

if [ "${PULSE_SKIP_BUILD:-0}" != "1" ]; then
  "$PULSE_REPO_ROOT/packaging/repo/build-arch-repo.sh"
  "$PULSE_REPO_ROOT/packaging/repo/build-apt-repo.sh"
fi

PAGES="$PULSE_REPO_ROOT/build/pages"
rm -rf "$PAGES"
mkdir -p "$PAGES/key"

cp -r "$PULSE_OUT/apt" "$PAGES/apt"
# -L: repo-add leaves the extension-less database names (pulse.db, pulse.files) as symlinks,
# but a static host does not resolve symlinks — publish them as real copies so pacman, which
# asks for `pulse.db`, gets the bytes.
cp -RL "$PULSE_OUT/arch" "$PAGES/arch"
GNUPGHOME="$PULSE_GNUPGHOME" gpg --armor --export > "$PAGES/key/pulse-repo.asc"
pulse_key_id > "$PAGES/key/fingerprint.txt"
cp "$PULSE_REPO_ROOT/packaging/repo/index.html" "$PAGES/index.html"
# Keep Pages from running the files through Jekyll.
: > "$PAGES/.nojekyll"

echo "assembled $PAGES:"
find "$PAGES" -maxdepth 2 -type f | sort | sed "s#^$PAGES/#  #"

if [ "${PULSE_NO_PUSH:-0}" = "1" ]; then
  echo "PULSE_NO_PUSH=1 — tree built but not pushed"
  exit 0
fi

REMOTE="$(git -C "$PULSE_REPO_ROOT" remote get-url origin)"
WT="$(mktemp -d)"
trap 'rm -rf "$WT"' EXIT
git -C "$WT" init -q
git -C "$WT" remote add origin "$REMOTE"
git -C "$WT" checkout -q -b gh-pages
cp -r "$PAGES"/. "$WT"/
git -C "$WT" add -A
git -C "$WT" -c user.name="Pulse packaging" -c user.email="maintainers@pulse.invalid" \
  commit -q -m "publish: Pulse $PULSE_VERSION package repositories"
git -C "$WT" push -q --force origin gh-pages
echo "pushed gh-pages to $REMOTE"
echo "site: https://ugwanjegrandson2010.github.io/pulse/"
