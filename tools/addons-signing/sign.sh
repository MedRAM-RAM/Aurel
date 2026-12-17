#!/usr/bin/env bash
# sign.sh <private-key.pem> <addons.json>  ->  writes <addons.json>.sig (DER ECDSA over SHA-256) and checks it.
set -euo pipefail
KEY="$1"; FILE="$2"
openssl dgst -sha256 -sign "$KEY" -out "$FILE.sig" "$FILE"
openssl pkey -in "$KEY" -pubout -out "$FILE.pub.tmp"
openssl dgst -sha256 -verify "$FILE.pub.tmp" -signature "$FILE.sig" "$FILE"
rm -f "$FILE.pub.tmp"
