#!/usr/bin/env bash
# Writes SHA256SUMS for every distributable in build/dist, plus a GPG signature
# when PULSE_GPG_KEY is set. The manifest is the integrity signal for the
# desktop builds, which are not code-signed.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DIST="${1:-$ROOT/build/dist}"
cd "$DIST"

shopt -s nullglob
FILES=(*.jar *.tar.gz *.deb *.rpm *.msi *.exe *.dmg *.zip *.apk)
if [ ${#FILES[@]} -eq 0 ]; then
  echo "no artifacts in $DIST" >&2
  exit 1
fi

sha256sum "${FILES[@]}" | sort -k2 > SHA256SUMS
echo "wrote $DIST/SHA256SUMS"
cat SHA256SUMS

if [ -n "${PULSE_GPG_KEY:-}" ] && command -v gpg >/dev/null 2>&1; then
  gpg --batch --yes --local-user "$PULSE_GPG_KEY" --armor --detach-sign SHA256SUMS
  echo "wrote $DIST/SHA256SUMS.asc"
fi
