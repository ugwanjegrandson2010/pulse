#!/usr/bin/env bash
# Builds the signed APT repository from the released .deb with apt-ftparchive, the same tool
# Debian's own archive uses.
#
#   packaging/repo/build-apt-repo.sh
#
# Output: build/repo-out/apt/
#   pool/main/p/pulse/pulse_<ver>_<arch>.deb
#   dists/stable/main/binary-<arch>/Packages(.gz)
#   dists/stable/Release, Release.gpg, InRelease
#
# Only the architectures whose .deb exists in build/dist are published, so the repo never
# advertises a package it cannot serve.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

command -v apt-ftparchive >/dev/null 2>&1 || { echo "apt-ftparchive is required (apt-utils)" >&2; exit 1; }
pulse_require_key

DIST="${PULSE_DIST:-stable}"
COMPONENT="main"
APTDIR="$PULSE_OUT/apt"

# Collect the .debs that were actually built (arm64 today; amd64 joins automatically once it
# exists in build/dist).
shopt -s nullglob
debs=("$PULSE_REPO_ROOT/build/dist"/pulse_"$PULSE_VERSION"_*.deb)
shopt -u nullglob
[ ${#debs[@]} -gt 0 ] || { echo "no pulse_${PULSE_VERSION}_*.deb in build/dist" >&2; exit 1; }

rm -rf "$APTDIR"
mkdir -p "$APTDIR/pool/main/p/pulse"

declare -A archs=()
for deb in "${debs[@]}"; do
  cp "$deb" "$APTDIR/pool/main/p/pulse/"
  a="$(dpkg-deb -f "$deb" Architecture)"
  archs["$a"]=1
done

for a in "${!archs[@]}"; do
  bin="$APTDIR/dists/$DIST/$COMPONENT/binary-$a"
  mkdir -p "$bin"
  ( cd "$APTDIR" && apt-ftparchive packages pool/main/p/pulse > "$bin/Packages" )
  gzip -9 -kf "$bin/Packages"
done

arch_list="$(printf '%s\n' "${!archs[@]}" | sort | paste -sd, -)"

( cd "$APTDIR" && apt-ftparchive \
    -o "APT::FTPArchive::Release::Origin=Pulse" \
    -o "APT::FTPArchive::Release::Label=Pulse" \
    -o "APT::FTPArchive::Release::Suite=$DIST" \
    -o "APT::FTPArchive::Release::Codename=$DIST" \
    -o "APT::FTPArchive::Release::Architectures=$arch_list" \
    -o "APT::FTPArchive::Release::Components=$COMPONENT" \
    -o "APT::FTPArchive::Release::Description=Pulse package repository" \
    release "dists/$DIST" > "dists/$DIST/Release" )

# Both signatures: Release.gpg (detached) and InRelease (clearsigned) are what apt accepts.
GNUPGHOME="$PULSE_GNUPGHOME" gpg --batch --yes --armor --digest-algo SHA256 \
  --detach-sign -o "$APTDIR/dists/$DIST/Release.gpg" "$APTDIR/dists/$DIST/Release"
GNUPGHOME="$PULSE_GNUPGHOME" gpg --batch --yes --digest-algo SHA256 \
  --clearsign -o "$APTDIR/dists/$DIST/InRelease" "$APTDIR/dists/$DIST/Release"

echo "published architectures: $arch_list"
echo "wrote:"
find "$APTDIR" -type f | sort | sed "s#^$APTDIR/#  #"
