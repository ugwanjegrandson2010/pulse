#!/usr/bin/env bash
# Builds and tests a native DMG for the architecture of the macOS host.
set -euo pipefail

if [[ $(uname -s) != Darwin ]]; then
  echo 'A macOS host with jpackage and hdiutil is required for a release DMG.' >&2
  exit 1
fi
case "$(uname -m)" in
  arm64) ARCH=arm64 ;;
  x86_64) ARCH=x64 ;;
  *) echo "Unsupported macOS architecture: $(uname -m)" >&2; exit 1 ;;
esac

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"
VERSION="${PULSE_VERSION:-1.2.0}"
DIST="$ROOT/build/dist"
GRADLE="${PULSE_GRADLE:-gradle}"
if [ -z "${PULSE_PACKAGE_JAR:-}" ]; then
  "$GRADLE" --no-daemon --console=plain :app-desktop:fatJar
fi
JAR="${PULSE_PACKAGE_JAR:-$ROOT/app-desktop/build/libs/pulse-$VERSION.jar}"

STAGE="$(mktemp -d)"
MOUNT="$STAGE/mount"
mounted=false
cleanup() {
  if "$mounted" && ! hdiutil detach "$MOUNT" >&2; then
    echo "Could not detach DMG; preserving $STAGE" >&2
    return 1
  fi
  rm -rf "$STAGE"
}
trap cleanup EXIT
mkdir -p "$STAGE/input" "$MOUNT" "$DIST"
cp "$JAR" "$STAGE/input/pulse.jar"

jpackage --type dmg --name Pulse --app-version "$VERSION" --vendor 'Pulse maintainers' \
  --mac-package-identifier dev.pulse.monitor --input "$STAGE/input" \
  --main-jar pulse.jar --main-class dev.pulse.app.MainKt --java-options -Xmx512m \
  --dest "$STAGE"

image="$STAGE/Pulse-$VERSION.dmg"
hdiutil verify "$image"
hdiutil attach -readonly -nobrowse -mountpoint "$MOUNT" "$image"
mounted=true
"$MOUNT/Pulse.app/Contents/MacOS/Pulse" --selftest | tee "$STAGE/selftest.log"
grep -F 'SELFTEST PASS' "$STAGE/selftest.log"
hdiutil detach "$MOUNT"
mounted=false

artifact="$DIST/Pulse-$VERSION-macos-$ARCH.dmg"
mv "$image" "$artifact"
echo "wrote $artifact"
