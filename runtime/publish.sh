#!/usr/bin/env bash
# Publishes the Jellyfin runtime archive as release "runtime-12.4.0" once. The app downloads it on first run
# (JellyfinBootstrapper.RUNTIME_URL); the SHA-256 below must match JellyfinBootstrapper.RUNTIME_SHA256.
set -euo pipefail
TAG=runtime-12.4.0
SHA=b46a06d949ee20c7c49d2a21c7da1259d026c9e55715f2efcabc10edf7230444
if gh release view "$TAG" >/dev/null 2>&1; then echo "$TAG already published"; exit 0; fi
OUT="${RUNNER_TEMP:-/tmp}/rt"; mkdir -p "$OUT"
cat "$(dirname "$0")"/jellyfin-bootstrap.tar.xz.part_a? > "$OUT/jellyfin-bootstrap.tar.xz"
echo "$SHA  jellyfin-bootstrap.tar.xz" > "$OUT/jellyfin-bootstrap.tar.xz.sha256"
(cd "$OUT" && sha256sum -c jellyfin-bootstrap.tar.xz.sha256)
gh release create "$TAG" "$OUT/jellyfin-bootstrap.tar.xz" "$OUT/jellyfin-bootstrap.tar.xz.sha256" \
  --target "${GITHUB_SHA:-main}" --prerelease --latest=false \
  --title "Jellyfin runtime 12.4.0 (downloaded by the app at first run)" \
  --notes "Runtime archive (.NET + Jellyfin 12.4.0 + FFmpeg) that Aurel Server downloads at first run. Not an app build. sha256: $SHA"
