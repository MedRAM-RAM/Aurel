#!/usr/bin/env bash
# Tries the ARM64 pack itself, the file that phones download (emulator.sh can only run its x86_64 twin): QEMU runs it with
# the system files of a real ARM64 Android, the oldest it supports or a current one. Python, start, login, search plugins,
# search, download.
#   arm64.sh <8|16> <pack.tar.gz>        needs qemu-user-static with binfmt, and root or sudo
set -uo pipefail
ANDROID=${1:?Android version}; PACK=$(realpath "${2:?pack}"); HERE=$(cd "$(dirname "$0")" && pwd)
SU=; [ "$(id -u)" = 0 ] || SU=sudo
W=$(mktemp -d); cd "$W"
. "$HERE/common.sh"
D=/data/local/tmp/q; R=$W/root; SITE=http://127.0.0.1:8099

# The image, where its system partition starts (Android 16: "system" inside the super partition), and a processor of its
# time: the oldest has none of the newer instructions, the newest signs pointers and tags memory.
case $ANDROID in
  8) CPU=cortex-a53 IMAGE=arm64-v8a-26_r02.zip; SHA=74785c6d7ce73a12e730bd2bceb075fb4c68e0052c8f79b78f9322b722c2923c; PART=offset=1048576; SYS=system;;
  16) CPU=max IMAGE=arm64-v8a-36_r02.zip; SHA=c6194eb8ace128b174ea86b5fbc0c78204147123b3b5ce6d0e3d615a06ad31d1
    PART=offset=3145728,sizelimit=940404736; SYS=system/system;;
  *) echo "no image for Android $ANDROID"; exit 1;;
esac
curl -fsSL --retry 4 -o sys.zip "https://dl.google.com/android/repository/sys-img/android/$IMAGE"
echo "$SHA  sys.zip" | sha256sum -c - || exit 1
unzip -qj sys.zip arm64-v8a/system.img && rm sys.zip
mkdir -p system "$R"/{system,etc,proc,dev,sys,linkerconfig,apex/com.android.runtime} "$R$D/home/.config/qBittorrent" "$R$D/tmp"
MOUNTS=()
mnt() { $SU mount "$@" && MOUNTS+=("${@: -1}"); }
end() { $SU pkill -f "^$D/"; kill %1 2>/dev/null; sleep 1; for ((i = ${#MOUNTS[@]}; i--; )); do $SU umount "${MOUNTS[i]}"; done; }
trap end EXIT
mnt -o "loop,ro,$PART" system.img "$W/system" || exit 1
mnt --bind "$W/$SYS" "$R/system"; mnt --bind "$R/system/etc" "$R/etc"
mnt --bind /dev "$R/dev"; mnt --bind /sys "$R/sys"; mnt -t proc proc "$R/proc"
if [ -f "$R/system/apex/com.android.runtime.apex" ]; then  # since Android 10 the C library and the linker are a module
  unzip -qj "$R/system/apex/com.android.runtime.apex" apex_payload.img
  mnt -o loop,ro apex_payload.img "$R/apex/com.android.runtime" || exit 1
  $SU chroot "$R" /apex/com.android.runtime/bin/linkerconfig --target /linkerconfig 2>/dev/null
fi

tar xzf "$PACK" -C "$R$D"; conf > "$R$D/home/.config/qBittorrent/qBittorrent.conf"; cp "$HERE/selftest.py" "$R$D/"
android() { # command...: runs it there, with the environment Aurel Server gives qBittorrent
  $SU env -i QEMU_CPU=$CPU HOME=$D/home XDG_CONFIG_HOME=$D/home/.config XDG_DATA_HOME=$D/home/.local/share XDG_CACHE_HOME=$D/home/.cache \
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
result "ARM64 pack on Android $ANDROID"
