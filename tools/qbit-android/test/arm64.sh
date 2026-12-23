#!/usr/bin/env bash
# Tries the ARM64 pack itself, the file that phones download (emulator.sh can only run its x86_64 twin): QEMU runs it in
# the real system files of Android 8, the oldest version it supports. Start, login, search plugins, search, download.
#   arm64.sh <pack.tar.gz>        needs qemu-user-static with binfmt, and root or sudo
set -uo pipefail
PACK=$(realpath "${1:?pack}"); HERE=$(cd "$(dirname "$0")" && pwd)
SU=; [ "$(id -u)" = 0 ] || SU=sudo
W=$(mktemp -d); cd "$W"
. "$HERE/common.sh"
D=/data/local/tmp/q; R=$W/root; SITE=http://127.0.0.1:8099

curl -fsSL --retry 4 -o sys.zip https://dl.google.com/android/repository/sys-img/android/arm64-v8a-26_r02.zip
echo "74785c6d7ce73a12e730bd2bceb075fb4c68e0052c8f79b78f9322b722c2923c  sys.zip" | sha256sum -c - || exit 1
unzip -qj sys.zip arm64-v8a/system.img && rm sys.zip
mkdir -p "$R"/{system,etc,proc,dev,sys} "$R$D/home/.config/qBittorrent" "$R$D/tmp"
$SU mount -o loop,ro,offset=1048576 system.img "$R/system" || exit 1
for m in "$R/system/etc:etc" /dev:dev /sys:sys; do $SU mount --bind "${m%:*}" "$R/${m##*:}"; done
$SU mount -t proc proc "$R/proc"
end() { $SU pkill -f "^$D/" ; kill %1 2>/dev/null; sleep 1; for m in proc sys dev etc system; do $SU umount "$R/$m"; done; }
trap end EXIT

tar xzf "$PACK" -C "$R$D"; conf > "$R$D/home/.config/qBittorrent/qBittorrent.conf"; cp "$HERE/selftest.py" "$R$D/"
android() { # command...: runs it there, with the environment Aurel Server gives qBittorrent
  $SU env -i HOME=$D/home XDG_CONFIG_HOME=$D/home/.config XDG_DATA_HOME=$D/home/.local/share XDG_CACHE_HOME=$D/home/.cache \
    TMPDIR=$D/tmp LD_LIBRARY_PATH=$D/lib/qbittorrent PATH=$D/lib/qbittorrent/python/bin:/system/bin \
    SSL_CERT_FILE=$D/lib/qbittorrent/cacert.pem OPENSSL_CONF=/dev/null /usr/sbin/chroot "$R" "$@"
}
if android $D/lib/qbittorrent/python/bin/python3 -I -X utf8=1 $D/selftest.py offline; then pass "Python: modules, processes"; else fail "Python by itself"; fi

python3 "$HERE/site.py" make "$W/site" $SITE && { python3 "$HERE/site.py" serve "$W/site" 8099 > site.log 2>&1 & }
for start in first second; do
  android $D/bin/qbittorrent-nox --confirm-legal-notice --webui-port=9092 > qbt.log 2>&1 < /dev/null &
  if login; then pass "$start start and login, $(api $Q/app/version)"; else fail "$start start"; cat qbt.log; fi
  [ $start = second ] || { api -X POST $Q/app/shutdown; wait $!; }
done
plugins 2 $SITE/{aurelone,aureltwo}.py
ID=$(search "big buck" all); stopped "$ID" 90 || fail "the search does not end"
if [ "$(hits "$ID")" = "4 0" ]; then pass "search"; else fail "search results: $(hits "$ID")"; fi
api --data-urlencode "torrentUrl=$SITE/small.torrent" -d pluginName=aurelone $Q/search/downloadTorrent
if complete small 60; then pass "a search result downloads"; else fail "download of a search result"; fi
api $Q/log/main | j '[print(e["type"], e["message"][:220]) for e in d]'
api -X POST $Q/app/shutdown; wait $! && pass "a clean end"
result "ARM64 pack on Android 8"
