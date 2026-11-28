#!/usr/bin/env bash
# Builds the platform-independent fat jar and a runnable tarball.
# Requires: JDK 17+, a Gradle 8.x binary (PULSE_GRADLE overrides the command).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

GRADLE="${PULSE_GRADLE:-gradle}"
VERSION="${PULSE_VERSION:-1.0.0}"
ARCH="$(uname -m)"
case "$ARCH" in
  x86_64|amd64) ARCH_LABEL="x64" ;;
  aarch64|arm64) ARCH_LABEL="arm64" ;;
  *) ARCH_LABEL="$ARCH" ;;
esac

OUT="$ROOT/build/dist"
STAGE="$OUT/pulse-$VERSION-linux-$ARCH_LABEL"
rm -rf "$STAGE"
mkdir -p "$STAGE"

if [ -z "${PULSE_PACKAGE_JAR:-}" ]; then
  "$GRADLE" --no-daemon --console=plain :app-desktop:fatJar
fi
JAR="${PULSE_PACKAGE_JAR:-$ROOT/app-desktop/build/libs/pulse-$VERSION.jar}"
test -f "$JAR"

cp "$JAR" "$STAGE/pulse.jar"
cp "$ROOT/LICENSE" "$STAGE/LICENSE" 2>/dev/null || true
cp "$ROOT/README.md" "$STAGE/README.md"
mkdir -p "$STAGE/docs"
cp -r "$ROOT/docs/." "$STAGE/docs/" 2>/dev/null || true

cat > "$STAGE/pulse" <<'LAUNCH'
#!/usr/bin/env sh
# Pulse launcher. Uses PULSE_JAVA when set, otherwise the Java on PATH.
set -e
HERE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
JAVA_BIN="${PULSE_JAVA:-java}"
exec "$JAVA_BIN" -Xmx512m -Dfile.encoding=UTF-8 \
  -Dpulse.data="${PULSE_DATA:-$HOME/.local/share/pulse}" \
  -jar "$HERE/pulse.jar" "$@"
LAUNCH
chmod +x "$STAGE/pulse"

cat > "$STAGE/pulse.desktop" <<'DESKTOP'
[Desktop Entry]
Type=Application
Name=Pulse
GenericName=System Monitor
Comment=Hardware specifications and real-time system monitoring
Exec=pulse
Icon=dev.pulse.monitor
Terminal=false
Categories=System;Monitor;
Keywords=system;monitor;cpu;memory;gpu;network;process;
DESKTOP

tar -C "$OUT" -czf "$OUT/pulse-$VERSION-linux-$ARCH_LABEL.tar.gz" "pulse-$VERSION-linux-$ARCH_LABEL"
echo "wrote $OUT/pulse-$VERSION-linux-$ARCH_LABEL.tar.gz"
