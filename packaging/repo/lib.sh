#!/usr/bin/env bash
# Shared constants and payload assembly for the Pulse package repositories.
#
# Sourced by the repo builders. Nothing here talks to the network: the repositories are
# assembled from the already-built release artifacts in build/dist, so a repo build is as
# reproducible as the artifact it publishes.
set -euo pipefail

PULSE_REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PULSE_VERSION="${PULSE_VERSION:-1.0.0}"
PULSE_PKGREL="${PULSE_PKGREL:-1}"
PULSE_NAME="pulse-monitor-bin"
PULSE_URL="https://github.com/ugwanjegrandson2010/pulse"
PULSE_MAINTAINER="${PULSE_MAINTAINER:-Pulse maintainers <maintainers@pulse.invalid>}"
PULSE_GNUPGHOME="${PULSE_GNUPGHOME:-$PULSE_REPO_ROOT/build/repo-key}"
PULSE_OUT="${PULSE_OUT:-$PULSE_REPO_ROOT/build/repo-out}"

# The signing key id, read from the keyring rather than hard-coded, so a rebuilt keyring works.
pulse_key_id() {
  GNUPGHOME="$PULSE_GNUPGHOME" gpg --list-keys --with-colons 2>/dev/null \
    | awk -F: '/^fpr:/ {print $10; exit}'
}

pulse_require_key() {
  test -s "$PULSE_GNUPGHOME/pubring.kbx" || test -s "$PULSE_GNUPGHOME/pubring.gpg" || {
    echo "no signing key in $PULSE_GNUPGHOME" >&2
    echo "run packaging/repo/make-key.sh first" >&2
    exit 1
  }
}

# Path to the platform-independent fat jar. Falls back to build/dist, where the release build
# leaves it, so the repos publish exactly the released bytes.
pulse_jar() {
  local jar="${PULSE_PACKAGE_JAR:-$PULSE_REPO_ROOT/build/dist/pulse-$PULSE_VERSION.jar}"
  test -f "$jar" || {
    echo "missing jar: $jar" >&2
    echo "build it first: PULSE_VERSION=$PULSE_VERSION packaging/linux/build-tarball.sh" >&2
    exit 1
  }
  printf '%s\n' "$jar"
}

# The launcher is identical to the one the .deb and tarball ship, so every install path runs
# the same command with the same data directory.
pulse_launcher() {
  cat <<'LAUNCH'
#!/bin/sh
# Pulse launcher. Uses PULSE_JAVA when set, otherwise the Java on PATH.
set -e
JAVA_BIN="${PULSE_JAVA:-java}"
exec "$JAVA_BIN" -Xmx512m -Dfile.encoding=UTF-8 \
  -Dpulse.data="${PULSE_DATA:-$HOME/.local/share/pulse}" \
  -jar /opt/pulse/pulse.jar "$@"
LAUNCH
}
