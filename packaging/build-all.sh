#!/usr/bin/env bash
# Builds every artifact this host is capable of producing, then writes SHA256SUMS.
# On Linux: fat jar, tarball, .deb and, with cross-tools, .rpm and .exe/.zip.
# On macOS: fat jar and .dmg. On Windows use packaging/windows/build-msi.ps1.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

export PULSE_GRADLE="${PULSE_GRADLE:-gradle}"
export PULSE_VERSION="${PULSE_VERSION:-1.2.0}"
"$PULSE_GRADLE" --no-daemon --console=plain :app-desktop:fatJar
export PULSE_PACKAGE_JAR="$ROOT/app-desktop/build/libs/pulse-$PULSE_VERSION.jar"
test -f "$PULSE_PACKAGE_JAR"

case "$(uname -s)" in
  Linux)
    bash packaging/linux/build-tarball.sh
    bash packaging/linux/build-deb.sh
    if command -v rpmbuild >/dev/null 2>&1; then
      bash packaging/linux/build-rpm.sh
    else
      echo "rpmbuild not found: skipping .rpm (CI builds it on Fedora)" >&2
    fi
    if command -v makensis >/dev/null 2>&1; then
      bash packaging/windows/build-exe.sh
    else
      echo "makensis not found: skipping the Windows .exe installer" >&2
    fi
    echo 'Native .dmg files are built and tested on macOS only.' >&2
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
cp "$PULSE_PACKAGE_JAR" build/dist/
bash packaging/checksums.sh
