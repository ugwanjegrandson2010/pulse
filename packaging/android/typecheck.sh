#!/usr/bin/env bash
# Type-checks the Android Kotlin on a host that cannot build an APK.
#
# Building an APK needs `aapt2`, which has no aarch64 Linux build (see docs/ANDROID.md). But
# `aapt2` is only needed to *compile resources*; the Kotlin can still be compiled against a real
# `android.jar` and real AndroidX artifacts. That is what this script does, so a Kotlin error is
# found here instead of on the first CI run.
#
#   packaging/android/typecheck.sh
#
# It is NOT part of any build. It downloads (and caches) the platform and the AAR graph, then
# compiles `android/app/src/main/kotlin` with the Kotlin compiler and the Compose plugin.
#
# What it proves: the Kotlin type-checks. What it does NOT prove: resource compilation, manifest
# merging, dexing, packaging, or that the app runs — those still need the Android SDK and a device.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WORK="${PULSE_ANDROID_TYPECHECK_DIR:-$ROOT/build/android-typecheck}"
ANDROID_API="${PULSE_ANDROID_API:-35}"
KOTLIN_VERSION="${PULSE_KOTLIN_VERSION:-2.1.21}"
GRADLE_BIN="${PULSE_GRADLE_BIN:-gradle}"
mkdir -p "$WORK"

# ------------------------------------------------------------------ 1. android.jar
JAR="$WORK/android-$ANDROID_API/android.jar"
if [ ! -f "$JAR" ]; then
  echo "==> fetching the API $ANDROID_API platform (android.jar)"
  mkdir -p "$WORK/platform"
  ( cd "$WORK/platform"
    curl -fsSL --retry 3 -o platform.zip \
      "https://dl.google.com/android/repository/platform-${ANDROID_API}_r02.zip"
    unzip -o -q platform.zip "android-${ANDROID_API}/android.jar"
    mv "android-${ANDROID_API}/android.jar" "$JAR" )
  rm -rf "$WORK/platform"
fi
test -f "$JAR"

# ------------------------------------------------------------------ 2. the AndroidX/Compose classpath
CP="$WORK/cp"
if [ ! -d "$CP" ] || [ -z "$(ls -A "$CP" 2>/dev/null)" ]; then
  echo "==> resolving the Compose/AndroidX AAR graph (this is what AGP does internally)"
  python3 "$(dirname "${BASH_SOURCE[0]}")/aar-classpath.py" "$CP"
fi
test -n "$(ls -A "$CP")"

# ------------------------------------------------------------------ 3. compile
echo "==> compiling android/app/src/main/kotlin"
PROJ="$WORK/project"
rm -rf "$PROJ"
mkdir -p "$PROJ"
cat > "$PROJ/settings.gradle.kts" <<'EOF'
rootProject.name = "pulse-android-typecheck"
EOF
cat > "$PROJ/build.gradle.kts" <<EOF
plugins {
    kotlin("jvm") version "$KOTLIN_VERSION"
    id("org.jetbrains.kotlin.plugin.compose") version "$KOTLIN_VERSION"
}
repositories { google(); mavenCentral() }
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation(files("$JAR"))
    implementation(files("$ROOT/core/build/libs/core-1.1.0.jar"))
    implementation(fileTree("$CP") { include("*.jar") })
}
kotlin { jvmToolchain(17) }
sourceSets { main { kotlin.srcDir("$ROOT/android/app/src/main/kotlin") } }
EOF

# The core jar is a build output, not a source of truth: build it if it is missing.
if [ ! -f "$ROOT/core/build/libs/core-1.1.0.jar" ]; then
  echo "==> building :core first"
  ( cd "$ROOT" && "$GRADLE_BIN" --no-daemon --console=plain :core:jar )
fi

"$GRADLE_BIN" --no-daemon --console=plain --project-dir "$PROJ" compileKotlin
echo
echo "ANDROID TYPECHECK PASS · the Kotlin compiles against android.jar $ANDROID_API and the resolved AndroidX graph"
echo "note: no APK is produced; resources, dexing and packaging still need the Android SDK."
