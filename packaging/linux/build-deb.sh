#!/usr/bin/env bash
# Builds a Debian package from the fat jar. No jpackage, no root, no network.
# Layout follows FHS: /opt/pulse for the payload, /usr/bin/pulse for the launcher,
# /usr/share/applications for the menu entry.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

GRADLE="${PULSE_GRADLE:-gradle}"
VERSION="${PULSE_VERSION:-1.0.0}"
MACHINE="$(uname -m)"
case "$MACHINE" in
  x86_64|amd64) DEB_ARCH="amd64" ;;
  aarch64|arm64) DEB_ARCH="arm64" ;;
  *) DEB_ARCH="$MACHINE" ;;
esac

command -v dpkg-deb >/dev/null 2>&1 || { echo "dpkg-deb is required" >&2; exit 1; }

if [ -z "${PULSE_PACKAGE_JAR:-}" ]; then
  "$GRADLE" --no-daemon --console=plain :app-desktop:fatJar
fi
JAR="${PULSE_PACKAGE_JAR:-$ROOT/app-desktop/build/libs/pulse-$VERSION.jar}"
test -f "$JAR"

OUT="$ROOT/build/dist"
PKG="$OUT/pulse_${VERSION}_${DEB_ARCH}"
rm -rf "$PKG"
mkdir -p "$PKG/DEBIAN" "$PKG/opt/pulse" "$PKG/usr/bin" "$PKG/usr/share/applications" \
         "$PKG/usr/share/icons/hicolor/scalable/apps" "$PKG/usr/share/doc/pulse"

cp "$JAR" "$PKG/opt/pulse/pulse.jar"
cp "$ROOT/README.md" "$PKG/usr/share/doc/pulse/README.md"
[ -f "$ROOT/LICENSE" ] && cp "$ROOT/LICENSE" "$PKG/usr/share/doc/pulse/copyright"
[ -f "$ROOT/assets/icons/pulse.svg" ] && cp "$ROOT/assets/icons/pulse.svg" \
  "$PKG/usr/share/icons/hicolor/scalable/apps/dev.pulse.monitor.svg"

cat > "$PKG/usr/bin/pulse" <<'LAUNCH'
#!/bin/sh
set -e
JAVA_BIN="${PULSE_JAVA:-java}"
exec "$JAVA_BIN" -Xmx512m -Dfile.encoding=UTF-8 \
  -Dpulse.data="${PULSE_DATA:-$HOME/.local/share/pulse}" \
  -jar /opt/pulse/pulse.jar "$@"
LAUNCH
chmod 0755 "$PKG/usr/bin/pulse"

cat > "$PKG/usr/share/applications/dev.pulse.monitor.desktop" <<'DESKTOP'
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

INSTALLED_KB="$(du -sk "$PKG" | cut -f1)"
cat > "$PKG/DEBIAN/control" <<CONTROL
Package: pulse
Version: $VERSION
Section: utils
Priority: optional
Architecture: $DEB_ARCH
Installed-Size: $INSTALLED_KB
Maintainer: Pulse maintainers <maintainers@pulse.invalid>
Depends: java17-runtime | openjdk-17-jre
Recommends: libnotify4
Description: Hardware inspector and real-time system monitor
 Pulse reports hardware specifications (CPU, memory, GPU, storage, network,
 firmware) and monitors CPU, memory, disk, network, GPU and battery in real
 time, with local history, process inspection and user-owned backup/sync.
 .
 This build is unsigned. Verify it against the published SHA256SUMS.
CONTROL

cat > "$PKG/DEBIAN/postinst" <<'POST'
#!/bin/sh
set -e
if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database -q /usr/share/applications || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
  gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi
exit 0
POST
chmod 0755 "$PKG/DEBIAN/postinst"

cat > "$PKG/DEBIAN/prerm" <<'PRE'
#!/bin/sh
set -e
exit 0
PRE
chmod 0755 "$PKG/DEBIAN/prerm"

mkdir -p "$OUT"
dpkg-deb --root-owner-group --build "$PKG" "$OUT/pulse_${VERSION}_${DEB_ARCH}.deb"
echo "wrote $OUT/pulse_${VERSION}_${DEB_ARCH}.deb"
