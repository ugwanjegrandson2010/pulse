#!/usr/bin/env bash
# Builds the .rpm on Fedora/RHEL. On other distributions run this inside the
# CI container defined in ci/build.yml.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

GRADLE="${PULSE_GRADLE:-gradle}"
VERSION="${PULSE_VERSION:-1.0.0}"
TOPDIR="${PULSE_RPM_TOPDIR:-$ROOT/build/rpm}"

command -v rpmbuild >/dev/null 2>&1 || { echo "rpmbuild is required (dnf install rpm-build)" >&2; exit 1; }

if [ -z "${PULSE_PACKAGE_JAR:-}" ]; then
  "$GRADLE" --no-daemon --console=plain :app-desktop:fatJar
fi
JAR="${PULSE_PACKAGE_JAR:-$ROOT/app-desktop/build/libs/pulse-$VERSION.jar}"
test -f "$JAR"

rm -rf "$TOPDIR"
mkdir -p "$TOPDIR"/{BUILD,BUILDROOT,RPMS,SOURCES,SPECS,SRPMS}
cp "$JAR" "$TOPDIR/SOURCES/pulse.jar"
cp "$ROOT/packaging/linux/dev.pulse.monitor.desktop" "$TOPDIR/SOURCES/"
cp "$ROOT/assets/icons/pulse.svg" "$TOPDIR/SOURCES/dev.pulse.monitor.svg"
cp "$ROOT/packaging/linux/pulse.spec" "$TOPDIR/SPECS/"

rpmbuild --define "_topdir $TOPDIR" --define "version $VERSION" -bb "$TOPDIR/SPECS/pulse.spec"
mkdir -p "$ROOT/build/dist"
find "$TOPDIR/RPMS" -name '*.rpm' -exec cp {} "$ROOT/build/dist/" \;
echo "wrote:"
find "$ROOT/build/dist" -name '*.rpm' -printf '  %p\n'
