#!/usr/bin/env bash
# Makes the ECDSA P-256 key pair for signing addons.json and prints the public key for addons_public_keys.txt.
set -euo pipefail
OUT="${1:-addons-signing.pem}"
[ -e "$OUT" ] && { echo "$OUT exists; not overwriting" >&2; exit 1; }
umask 077
openssl ecparam -name prime256v1 -genkey -noout -out "$OUT"
echo "Private key written to $OUT (keep it secret, do not commit it)."
echo "Public key (one line for app/src/main/assets/addons_public_keys.txt):"
openssl pkey -in "$OUT" -pubout -outform DER | base64 | tr -d '\n'
echo
