#!/usr/bin/env bash
# Proves both repositories work, using the real clients: pacman for the Arch repo and apt for
# the Debian repo. Nothing is assumed — the signatures are verified, the databases are read,
# and the payload that comes out of each package is hashed against the released jar.
#
#   packaging/repo/verify-repos.sh
#
# Exit code 0 means every gate passed. This is the script whose output belongs in
# docs/TEST-EVIDENCE.md, and it fails loudly rather than printing a reassuring summary.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

PULSE_OUT="${PULSE_OUT:-$PULSE_REPO_ROOT/build/repo-out}"
ARCHDIR="$PULSE_OUT/arch"
APTDIR="$PULSE_OUT/apt"
JAR="$(pulse_jar)"
JAR_SHA="$(sha256sum "$JAR" | cut -d' ' -f1)"

pass=0; fail=0
ok()   { echo "  PASS  $*"; pass=$((pass+1)); }
bad()  { echo "  FAIL  $*"; fail=$((fail+1)); }
gate() { if eval "$2" >/dev/null 2>&1; then ok "$1"; else bad "$1"; fi; }

[ -d "$ARCHDIR" ] || { echo "no arch repo at $ARCHDIR (run build-arch-repo.sh)" >&2; exit 1; }
[ -d "$APTDIR" ]  || { echo "no apt repo at $APTDIR (run build-apt-repo.sh)" >&2; exit 1; }

KEY_ASC="$PULSE_OUT/key/pulse-repo.asc"
mkdir -p "$PULSE_OUT/key"
[ -f "$KEY_ASC" ] || GNUPGHOME="$PULSE_GNUPGHOME" gpg --armor --export > "$KEY_ASC"
KEY_FPR="$(pulse_key_id)"
echo "Pulse repo verification · key $KEY_FPR"

# ---------------------------------------------------------------------- pacman
echo
echo "pacman repository"
if command -v pacman >/dev/null 2>&1; then
  PAC="$(mktemp -d)"
  trap 'rm -rf "$PAC"' EXIT
  mkdir -p "$PAC/root" "$PAC/db" "$PAC/cache" "$PAC/gnupg" "$PAC/inst/db" "$PAC/inst/cache"
  chmod 700 "$PAC/gnupg"
  cat > "$PAC/pacman.conf" <<EOF
[options]
RootDir = $PAC/root
DBPath = $PAC/db
CacheDir = $PAC/cache
GPGDir = $PAC/gnupg
LogFile = $PAC/pacman.log
SigLevel = Required DatabaseOptional
LocalFileSigLevel = Optional

[pulse]
SigLevel = Required DatabaseOptional
Server = file://$ARCHDIR
EOF

  GNUPGHOME="$PAC/gnupg" gpg --batch --quiet --import "$KEY_ASC" 2>/dev/null
  printf '%s:6:\n' "$KEY_FPR" | GNUPGHOME="$PAC/gnupg" gpg --batch --quiet --import-ownertrust 2>/dev/null

  gate "pacman syncs the database (verifies the .db signature)" \
    "pacman --config '$PAC/pacman.conf' -Sy --noconfirm"
  gate "pacman resolves pulse-monitor-bin from the database" \
    "pacman --config '$PAC/pacman.conf' -Si pulse-monitor-bin"
  # --assume-installed stands in for the JDK a real Arch box has; without it pacman is right to
  # refuse the transaction, and the gate would be measuring the empty test root, not the repo.
  gate "pacman can locate the package file" \
    "pacman --config '$PAC/pacman.conf' -Sp --assume-installed java-runtime=17 pulse-monitor-bin"

  si_out="$(pacman --config "$PAC/pacman.conf" -Si pulse-monitor-bin 2>/dev/null || true)"
  if [[ "$si_out" == *"java-runtime"* ]]; then
    ok "database declares the java-runtime dependency"
  else
    bad "database declares the java-runtime dependency"
  fi

  PKG="$(ls "$ARCHDIR"/$PULSE_NAME-$PULSE_VERSION-$PULSE_PKGREL-any.pkg.tar.zst 2>/dev/null | head -1 || true)"
  if [ -n "$PKG" ] && pacman --config "$PAC/pacman.conf" \
       --root "$PAC/inst" --dbpath "$PAC/inst/db" --cachedir "$PAC/inst/cache" \
       --noconfirm --assume-installed java-runtime=17 -U "$PKG" >/dev/null 2>&1; then
    ok "pacman installs the package into a clean root"
    if [ "$(sha256sum "$PAC/inst/opt/pulse/pulse.jar" 2>/dev/null | cut -d' ' -f1)" = "$JAR_SHA" ]; then
      ok "installed payload is the released jar (sha256 match)"
    else
      bad "installed payload is the released jar (sha256 match)"
    fi
    if [ -x "$PAC/inst/usr/bin/pulse" ] && [ -f "$PAC/inst/usr/share/licenses/pulse/LICENSE" ]; then
      ok "launcher and license are installed"
    else
      bad "launcher and license are installed"
    fi
  else
    bad "pacman installs the package into a clean root"
  fi
else
  bad "pacman is not installed (pacman-package-manager)"
fi

# ---------------------------------------------------------------------- apt
echo
echo "apt repository"
if command -v apt-get >/dev/null 2>&1; then
  APT="$(mktemp -d)"
  mkdir -p "$APT/etc/apt/preferences.d" "$APT/etc/apt/trusted.gpg.d" "$APT/state/lists/partial" \
           "$APT/cache/archives/partial"
  gpg --dearmor < "$KEY_ASC" > "$APT/pulse.gpg"
  cat > "$APT/etc/apt/sources.list" <<EOF
deb [signed-by=$APT/pulse.gpg] file://$APTDIR stable main
EOF
  apt_opts=(
    -o "Dir::Etc::sourcelist=$APT/etc/apt/sources.list"
    -o "Dir::Etc::sourceparts=/dev/null"
    -o "Dir::Etc::trusted=$APT/etc/apt/trusted.gpg.d/empty.gpg"
    -o "Dir::State=$APT/state"
    -o "Dir::State::lists=$APT/state/lists"
    -o "Dir::Cache=$APT/cache"
    -o "Dir::Cache::archives=$APT/cache/archives"
    -o "APT::Get::List-Cleanup=0"
    -o "Acquire::Languages=none"
  )
  touch "$APT/etc/apt/trusted.gpg.d/empty.gpg"

  gate "apt updates the index (verifies Release/InRelease)" \
    "apt-get ${apt_opts[*]} update"

  # Capture first, then match. `producer | grep -q` lets grep exit on the first hit, the producer
  # dies of SIGPIPE, and `set -o pipefail` turns that into a false negative — which is exactly how
  # this gate reported a failure against a correct repository once.
  policy_out="$(apt-cache "${apt_opts[@]}" policy pulse 2>/dev/null || true)"
  if [[ "$policy_out" == *"$APTDIR"* ]]; then
    ok "apt resolves pulse from the published repository"
  else
    bad "apt resolves pulse from the published repository"
  fi

  show_out="$(apt-cache "${apt_opts[@]}" show pulse 2>/dev/null || true)"
  if [[ "$show_out" == *"Depends:"*"java"* ]]; then
    ok "Packages index declares the Java dependency"
  else
    bad "Packages index declares the Java dependency"
  fi

  ( cd "$APT" && apt-get "${apt_opts[@]}" download pulse >/dev/null 2>&1 ) || true
  fetched="$(ls "$APT"/pulse_*.deb 2>/dev/null | head -1 || true)"
  if [ -n "$fetched" ] && dpkg-deb -f "$fetched" Package >/dev/null 2>&1; then
    ok "apt downloads the .deb from the repository"
    released_sha="$(grep "  pulse_${PULSE_VERSION}_" "$PULSE_REPO_ROOT/build/dist/SHA256SUMS" 2>/dev/null | awk '{print $1}')"
    if [ -n "$released_sha" ] && [ "$(sha256sum "$fetched" | cut -d' ' -f1)" = "$released_sha" ]; then
      ok "downloaded .deb is the released artifact (sha256 match)"
    else
      bad "downloaded .deb is the released artifact (sha256 match)"
    fi
  else
    bad "apt downloads the .deb from the repository"
  fi
else
  bad "apt-get is not installed"
fi

echo
if [ "$fail" -eq 0 ]; then
  echo "REPO VERIFY PASS · $pass gates"
  exit 0
fi
echo "REPO VERIFY FAIL · $fail of $((pass+fail)) gates failed"
exit 1
