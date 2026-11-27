#!/usr/bin/env bash
# Builds every artifact this host is capable of producing, then writes SHA256SUMS.
# On Linux: fat jar, tarball, .deb (and .rpm when rpmbuild exists).
# On macOS: fat jar and .dmg. On Windows use packaging/windows/build-msi.ps1.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

export PULSE_GRADLE="${PULSE_GRADLE:-gradle}"
export PULSE_VERSION="${PULSE_VERSION:-1.0.0}"

case "$(uname -s)" in
  Linux)
    bash packaging/linux/build-tarball.sh
    bash packaging/linux/build-deb.sh
    if command -v rpmbuild >/dev/null 2>&1; then
      bash packaging/linux/build-rpm.sh
    else
      echo "rpmbuild not found: skipping .rpm (CI builds it on Fedora)" >&2
    fi
    ;;
  Darwin)
    bash packaging/macos/build-dmg.sh
    ;;
  *)
    echo "Unsupported host $(uname -s); use the Windows or macOS script directly." >&2
    exit 1
    ;;
esac

mkdir -p build/dist
cp "app-desktop/build/libs/pulse-${PULSE_VERSION}.jar" build/dist/ 2>/dev/null || true
bash packaging/checksums.sh
