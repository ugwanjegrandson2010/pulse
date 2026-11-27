#!/usr/bin/env bash
# Builds a macOS .dmg with a bundled runtime. Run on macOS with JDK 17+.
# The app is unsigned and unnotarised in v1.0.0: Gatekeeper will require a
# right-click > Open on first launch. Signing is added when certificates exist.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

GRADLE="${PULSE_GRADLE:-gradle}"
VERSION="${PULSE_VERSION:-1.0.0}"
DIST="$ROOT/build/dist"
mkdir -p "$DIST"

"$GRADLE" --no-daemon --console=plain :app-desktop:fatJar
JAR="$ROOT/app-desktop/build/libs/pulse-$VERSION.jar"
test -f "$JAR"

INPUT="$DIST/jpackage-input"
rm -rf "$INPUT"
mkdir -p "$INPUT"
cp "$JAR" "$INPUT/pulse.jar"

ARCH="$(uname -m)"
CASE_ARGS=()
[ "$ARCH" = "arm64" ] && CASE_ARGS=(--mac-package-identifier dev.pulse.monitor)

jpackage \
  --type dmg \
  --name Pulse \
  --app-version "$VERSION" \
  --vendor "Pulse maintainers" \
  --description "Hardware inspector and real-time system monitor" \
  --input "$INPUT" \
  --main-jar pulse.jar \
  --main-class dev.pulse.app.MainKt \
  --java-options -Xmx512m \
  --dest "$DIST" \
  "${CASE_ARGS[@]}"

echo "wrote:"
find "$DIST" -maxdepth 1 -name '*.dmg' -printf '  %p\n'
