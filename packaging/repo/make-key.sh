#!/usr/bin/env bash
# Creates the Pulse repository signing key. Run once per publishing machine; the private key
# stays in build/repo-key (git-ignored) and only the public half is ever published.
#
#   packaging/repo/make-key.sh
#
# A pre-existing key is never overwritten: delete build/repo-key by hand to rotate.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

if [ -s "$PULSE_GNUPGHOME/pubring.kbx" ] || [ -s "$PULSE_GNUPGHOME/pubring.gpg" ]; then
  echo "signing key already present in $PULSE_GNUPGHOME"
  echo "fingerprint: $(pulse_key_id)"
  exit 0
fi

mkdir -p "$PULSE_GNUPGHOME"
chmod 700 "$PULSE_GNUPGHOME"

batch="$(mktemp)"
trap 'rm -f "$batch"' EXIT
cat > "$batch" <<EOF
%echo Generating the Pulse repository signing key (RSA-3072)
Key-Type: RSA
Key-Length: 3072
Key-Usage: sign
Subkey-Type: RSA
Subkey-Length: 3072
Subkey-Usage: sign
Name-Real: Pulse Repository
Name-Email: repo@pulse-monitor.github.io
Expire-Date: 0
%no-protection
%commit
%echo done
EOF

GNUPGHOME="$PULSE_GNUPGHOME" gpg --batch --gen-key "$batch" >/dev/null 2>&1
echo "wrote $PULSE_GNUPGHOME"
echo "fingerprint: $(pulse_key_id)"
echo
echo "The public key is published at key/pulse-repo.asc by packaging/repo/publish-pages.sh."
