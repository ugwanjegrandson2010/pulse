#!/usr/bin/env bash
# Builds the Windows installer (.exe) and a portable Windows zip.
#
# Runs on Linux and macOS: makensis cross-builds the PE installer, and the
# Temurin 17 JRE for Windows x64 is downloaded from Adoptium and bundled, so
# the installer is self-contained — no Java needed on the target machine.
#
# Requires: makensis (apt install nsis / brew install makensis), 7z (7zip),
# curl. Builds the fat jar with Gradle first.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

VERSION="${PULSE_VERSION:-1.2.0}"
DIST="$ROOT/build/dist"
CACHE="$ROOT/build/cache"

command -v makensis >/dev/null 2>&1 || { echo "makensis is required (apt install nsis)" >&2; exit 1; }
command -v 7z >/dev/null 2>&1 || { echo "7z is required (apt install 7zip)" >&2; exit 1; }
command -v curl >/dev/null 2>&1 || { echo "curl is required" >&2; exit 1; }

GRADLE="${PULSE_GRADLE:-gradle}"
if [ -z "${PULSE_PACKAGE_JAR:-}" ]; then
  "$GRADLE" --no-daemon --console=plain :app-desktop:fatJar
fi
JAR="${PULSE_PACKAGE_JAR:-$ROOT/app-desktop/build/libs/pulse-$VERSION.jar}"
test -f "$JAR"

# --- bundled runtime -------------------------------------------------------
JRE_URL='https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jre_x64_windows_hotspot_17.0.21.1_2.zip'
JRE_SHA256='739d8f2fd286dc2736d55cc8c9260980baefd275ad48cda242335bb0f08e0795'
JRE_ZIP="$CACHE/pulse-win-x64-jre.zip"
verify_jre() {
  printf '%s  %s\n' "$JRE_SHA256" "$1" | shasum -a 256 -c -
}
mkdir -p "$CACHE"
if [ ! -f "$JRE_ZIP" ]; then
  echo "downloading Temurin 17 JRE for Windows x64 ..."
  curl -fL --retry 3 -o "$JRE_ZIP.tmp" "$JRE_URL"
  verify_jre "$JRE_ZIP.tmp"
  mv "$JRE_ZIP.tmp" "$JRE_ZIP"
fi
verify_jre "$JRE_ZIP"
7z t "$JRE_ZIP" >/dev/null || { echo "corrupt JRE archive: $JRE_ZIP" >&2; exit 1; }

# --- stage -----------------------------------------------------------------
STAGE="$(mktemp -d "$ROOT/build/nsis.XXXXXX")"
trap 'rm -rf "$STAGE"' EXIT
cp "$JAR" "$STAGE/pulse.jar"
cp "$ROOT/LICENSE" "$ROOT/README.md" "$STAGE/"
cp "$ROOT/packaging/windows/pulse.nsi" "$STAGE/"

cat > "$STAGE/pulse.cmd" <<'CMD'
@echo off
setlocal
set "DIR=%~dp0"
set "JAVA=%DIR%runtime\bin\java.exe"
if exist "%JAVA%" goto run
set "JAVA=%JAVA_HOME%\bin\java.exe"
if exist "%JAVA%" goto run
where java.exe >nul 2>nul
if errorlevel 1 (
  echo Pulse: no Java 17+ runtime found. Reinstall Pulse with its bundled runtime.
  pause
  exit /b 127
)
set "JAVA=java.exe"
:run
"%JAVA%" -Xmx512m -Dfile.encoding=UTF-8 -jar "%DIR%pulse.jar" %*
CMD

7z x -y -o"$STAGE/.jre" "$JRE_ZIP" >/dev/null
JAVAW="$(find "$STAGE/.jre" -name javaw.exe | head -1)"
[ -n "$JAVAW" ] || { echo "no javaw.exe inside the JRE archive" >&2; exit 1; }
JRE_ROOT="$(dirname "$(dirname "$JAVAW")")"
mv "$JRE_ROOT" "$STAGE/runtime"
rm -rf "$STAGE/.jre"
test -f "$STAGE/runtime/bin/javaw.exe"
test -f "$STAGE/runtime/bin/java.exe"

# Installer and shortcut icon, when ImageMagick can rasterise the SVG.
if command -v convert >/dev/null 2>&1 && [ -f "$ROOT/assets/icons/pulse.svg" ]; then
  convert -background none -density 192 "$ROOT/assets/icons/pulse.svg" -resize 256x256 \
    -define icon:auto-resize=256,128,64,48,32,16 "$STAGE/pulse.ico" 2>/dev/null \
    || rm -f "$STAGE/pulse.ico"
fi

# NSIS 3.10 has no !ifexist, so the script asks us what the staging folder
# holds instead. Always written — pulse.nsi includes it unconditionally.
{
  [ -f "$STAGE/pulse.ico" ] && echo '!define HAVE_ICON'
  [ -f "$STAGE/runtime/bin/javaw.exe" ] && echo '!define HAVE_JAVAW'
  true
} > "$STAGE/pulse-flags.nsh"

# --- build -----------------------------------------------------------------
( cd "$STAGE" && makensis -V2 -DPULSE_VERSION="$VERSION" pulse.nsi )
EXE="$STAGE/Pulse-$VERSION-windows-x64.exe"
test -f "$EXE"

# Compare actual extracted bytes, including extensionless JVM files.
7z x -y -o"$STAGE/verified" "$EXE" >/dev/null
for path in pulse.jar pulse.cmd runtime/bin/java.exe runtime/bin/javaw.exe runtime/release runtime/lib/modules; do
  cmp "$STAGE/$path" "$STAGE/verified/$path"
done

mkdir -p "$DIST"

# Build a fresh archive so obsolete files cannot persist across releases.
ZIP="pulse-$VERSION-windows-x64.zip"
( cd "$STAGE" && 7z a -tzip -mx=5 "$ZIP" \
    pulse.jar pulse.cmd LICENSE README.md runtime >/dev/null )
7z t "$STAGE/$ZIP" >/dev/null
mv "$EXE" "$STAGE/$ZIP" "$DIST/"

echo "wrote:"
echo "  $DIST/Pulse-$VERSION-windows-x64.exe"
echo "  $DIST/pulse-$VERSION-windows-x64.zip"
