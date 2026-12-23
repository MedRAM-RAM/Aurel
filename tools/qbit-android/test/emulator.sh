#!/usr/bin/env bash
# Tries the x86_64 pack on one Android version, inside an app like Aurel Server (test/app): login, search plugins, search,
# downloads to internal storage, shared storage and an SD card, a killed process, a cleared cache.
# Every check prints PASS or FAIL; the script fails if one did, after qBittorrent's log and the system's.
#   emulator.sh <system image> <pack.tar.gz> [symbols.gz]
set -uo pipefail
IMG=${1:?system image, e.g. system-images;android-34;default;x86_64}; PACK=$(realpath "${2:?pack}"); SYMBOLS=${3:+$(realpath "$3")}
HERE=$(cd "$(dirname "$0")" && pwd)
SDK=${ANDROID_HOME:?}; ADB=$SDK/platform-tools/adb
PKG=com.medram.aurelserver; F=/data/data/$PKG/files; U=$F/usr; H=$F/home
W=$(mktemp -d); cd "$W"
. "$HERE/common.sh"
sh_() { timeout 60 "$ADB" shell "$@" | tr -d '\r'; }
as_app() { timeout 60 "$ADB" shell run-as $PKG "$@" | tr -d '\r'; }

# ---------------------------------------------------------------- the emulator
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null
sudo udevadm control --reload-rules && sudo udevadm trigger --name-match=kvm
for _ in 1 2 3; do  # a download that breaks off is tried again
  yes 2>/dev/null | "$SDK/cmdline-tools/latest/bin/sdkmanager" --install emulator platform-tools "$IMG" | tail -1
  [ -f "$SDK/${IMG//;//}/package.xml" ] && break
done
export ANDROID_AVD_HOME=$W/avd; mkdir -p "$ANDROID_AVD_HOME"
echo no | "$SDK/cmdline-tools/latest/bin/avdmanager" create avd -n qbt -k "$IMG" -d pixel --force >/dev/null
"$SDK/emulator/emulator" -avd qbt -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot -show-kernel \
  -memory 4096 -cores 4 -partition-size 8000 > emulator.log 2>&1 &
timeout 300 "$ADB" wait-for-device || { echo "the emulator did not start"; tail -60 emulator.log; exit 1; }
for _ in $(seq 1 90); do [ "$(timeout 10 "$ADB" shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 4; done
sleep 10
API=$(sh_ getprop ro.build.version.sdk)
BOOT=$(date +%s)
echo "===== Android $(sh_ getprop ro.build.version.release) (API $API), page size $(sh_ getconf PAGE_SIZE 2>/dev/null), $(sh_ 'uname -r')"
# Its simulated Wi-Fi driver (mac80211_hwsim, in no real phone) crashes the kernel of this image when many connections are
# open; Linux 4ee186fa7e40 repaired it after 5.15.41. The mobile network serves instead. Android 12L's image has the fault too,
# seen once, as Wi-Fi came back ("the phone restarted", hwsim_tx_info_frame_received_nl below it): run that job again.
[ "$API" = 33 ] && { sh_ svc wifi disable; sleep 5; }

# ---------------------------------------------------------------- the app
BT=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1); JAR=$(ls "$SDK"/platforms/android-3[0-9]/android.jar | sort -V | tail -1)
"$BT/aapt2" link -o app.apk -I "$JAR" --manifest "$HERE/app/AndroidManifest.xml" || exit 1
javac -nowarn -source 8 -target 8 -bootclasspath "$JAR" -d classes "$HERE/app/Run.java" 2>&1 | grep -v "^warning\|^Note\|^[0-9]* warning"
"$BT/d8" --min-api 26 --lib "$JAR" --output . $(find classes -name '*.class') && zip -qj app.apk classes.dex
"$BT/zipalign" -p 4 app.apk aligned.apk
keytool -genkeypair -keystore k.jks -storepass testtest -alias t -dname CN=test -keyalg RSA -validity 1000 2>/dev/null
"$BT/apksigner" sign --ks k.jks --ks-pass pass:testtest aligned.apk
"$ADB" install -g aligned.apk || exit 1
[ "$API" -ge 30 ] && sh_ appops set $PKG MANAGE_EXTERNAL_STORAGE allow
sh_ dumpsys deviceidle whitelist +$PKG >/dev/null

run() { # name; the script on stdin: runs it inside the app
  cat > "$1.sh"; "$ADB" push "$1.sh" /data/local/tmp/ >/dev/null
  sh_ "chmod 644 /data/local/tmp/$1.sh; am start-foreground-service -n $PKG/.Run --es name $1" >/dev/null
}
finish() { # name seconds: waits for it and prints what it wrote
  for _ in $(seq 1 "$2"); do [ -n "$(as_app cat "files/$1.rc" 2>/dev/null | grep -v 'No such')" ] && break; sleep 1; done
  as_app cat "files/$1.log"; [ "$(as_app cat "files/$1.rc" 2>/dev/null)" = 0 ]
}

mkdir pack && tar xzf "$PACK" -C pack
"$ADB" push pack /data/local/tmp/ | tail -1
sh_ "chmod -R a+rX /data/local/tmp/pack"
run unpack <<SH
set -e
mkdir -p $U $H/.config/qBittorrent cache; cp -R /data/local/tmp/pack/* $U/
chmod 755 $U/bin/qbittorrent-nox $U/lib/qbittorrent/python/bin/python3; id; ls -l $U/bin $U/lib/qbittorrent
SH
finish unpack 90 || { fail "unpacking"; exit 1; }

# ---------------------------------------------------------------- Python by itself: every module, and processes
# The environment Aurel Server gives qBittorrent (MediaServiceManager, QBit.environment).
ENV="cd $U; export HOME=$H XDG_CONFIG_HOME=$H/.config XDG_DATA_HOME=$H/.local/share XDG_CACHE_HOME=$H/.cache TMPDIR=$H/.cache/qBittorrent/tmp \
LD_LIBRARY_PATH=$U/lib/qbittorrent PATH=$U/lib/qbittorrent/python/bin:$U/bin:\$PATH SSL_CERT_FILE=$U/lib/qbittorrent/cacert.pem OPENSSL_CONF=/dev/null OPENSSL_MODULES=$U/lib/ossl-modules; mkdir -p \$TMPDIR"
"$ADB" push "$HERE/selftest.py" /data/local/tmp/ >/dev/null; sh_ chmod 644 /data/local/tmp/selftest.py
run python <<SH
$ENV
exec python3 -I -X utf8=1 /data/local/tmp/selftest.py
SH
if finish python 90; then pass "Python: modules, processes, certificates"; else fail "Python by itself"; fi

# ---------------------------------------------------------------- qBittorrent
conf > qBittorrent.conf
"$ADB" push qBittorrent.conf /data/local/tmp/ >/dev/null; sh_ chmod 644 /data/local/tmp/qBittorrent.conf
as_app cp /data/local/tmp/qBittorrent.conf $H/.config/qBittorrent/qBittorrent.conf

"$ADB" forward tcp:9092 tcp:9092 >/dev/null
start_qbt() { run qbt <<SH
$ENV
exec ./bin/qbittorrent-nox --confirm-legal-notice --webui-port=9092
SH
}
pid() { sh_ pidof qbittorrent-nox; }
gone() { for _ in $(seq 1 "$1"); do [ -z "$(pid)" ] && return 0; sleep 1; done; return 1; }
T0=$(date +%s); start_qbt
if login; then pass "first start and login, $(($(date +%s) - T0)) s, $(api $Q/app/version)"; else fail "first start"; as_app cat files/qbt.log; "$ADB" logcat -d | tail -80; exit 1; fi
api -X POST $Q/app/shutdown; gone 20 || fail "shutdown"
start_qbt; if login; then pass "second start and login"; else fail "second start"; fi

SITE=http://10.0.2.2:8099
python3 "$HERE/site.py" make "$W/site" $SITE && (python3 "$HERE/site.py" serve "$W/site" 8099 > site.log 2>&1 &)
sh_ mkdir -p /sdcard/AurelServerMedia/torrents
api --data-urlencode 'json={"save_path":"/sdcard/AurelServerMedia/torrents"}' $Q/app/setPreferences || fail "preferences"

# ---------------------------------------------------------------- search
plugins 5 $SITE/{aurelone,aureltwo,aurelhttps,aurelslow}.py https://raw.githubusercontent.com/qbittorrent/search-plugins/master/nova3/engines/jackett.py
T0=$(date +%s); ID=$(search "big buck" "aurelone|aureltwo|aurelhttps")
stopped "$ID" 90 || fail "the search does not end"
HITS=$(hits "$ID")
if [ "$HITS" = "7 1" ]; then pass "search with 3 plugins, https included, $(($(date +%s) - T0)) s"; else fail "search results: $HITS"; api "$Q/search/results?id=$ID"; echo; fi

ID=$(search x aurelslow); sleep 6; P=$(sh_ "ps -A | grep -c python3"); api -d id="$ID" $Q/search/stop
for _ in $(seq 1 10); do L=$(sh_ "ps -A | grep -c python3"); [ "$L" = 0 ] && break; sleep 1; done
if [ "$P" -ge 2 ] && [ "$L" = 0 ]; then pass "a stopped search leaves no process ($P before)"; else fail "stopped search: $P processes before, $L after"; fi

api --data-urlencode "torrentUrl=$SITE/small.torrent" -d pluginName=aurelone $Q/search/downloadTorrent
if complete small 40; then pass "a search result downloads"; else fail "download of a search result"; fi

# ---------------------------------------------------------------- storage
add() { api -F "torrents=@$W/site/$1.torrent" -F "savepath=$2" ${3:+-F "$3"} $Q/torrents/add >/dev/null; }
forget
add names /sdcard/AurelServerMedia/torrents/a; add space /sdcard/AurelServerMedia/torrents/a
if complete names 40 && complete space 20; then pass "unusual file names on shared storage"; else fail "unusual file names on shared storage"; fi
sh_ ls -R /sdcard/AurelServerMedia/torrents/a
forget
sh_ sm set-virtual-disk true; sleep 5
for d in $(sh_ sm list-disks); do sh_ sm partition "$d" public; done; sleep 8; sh_ sm list-volumes all
VOL=$(sh_ sm list-volumes public | awk '$2=="mounted"{print $3; exit}')
if [ -n "$VOL" ]; then
  run sd <<< "touch /storage/$VOL/Android/data/$PKG/files/t && mount | grep '$VOL'"; finish sd 20
  add names "/storage/$VOL/Android/data/$PKG/files"
  if complete names 40; then pass "unusual file names on an SD card (FAT)"; else fail "unusual file names on an SD card (FAT)"; fi
  sh_ ls -R "/storage/$VOL/Android/data/$PKG/files"
  forget
else echo "no SD card on this image"; fi

mem() { sh_ "cat /proc/$(pid)/status" | awk '/VmHWM|VmRSS|RssAnon/{printf "%s %d MB  ", $1, $2/1024}'; }
big() { # folder label
  local t; t=$(date +%s); add big-bin "$1"
  if complete big.bin 150; then t=$(($(date +%s) - t + 1)); pass "512 MB to $2: $((512 / t)) MB/s, $(mem)"; else fail "512 MB to $2"; fi
}
big "$F/data" "internal storage"; forget
big /sdcard/AurelServerMedia/torrents "shared storage"
H1=$(sh_ "sha1sum /sdcard/AurelServerMedia/torrents/big.bin" | cut -c1-40); H2=$(sha1sum "$W/site/big.bin" | cut -c1-40)
if [ "$H1" = "$H2" ]; then pass "the file on the phone is the same"; else fail "the file differs: $H1 $H2"; fi
forget
kept() { # of 1000: what was there before this start, once qBittorrent has looked at the file
  api "$Q/torrents/info" | j "t=next(t for t in d if t['name']=='big.bin'); print(-1 if t['state'].startswith('checking') else (t['completed']-t['downloaded_session'])*1000//t['size'])"
}
found() { for _ in $(seq 1 60); do B=$(kept); [ "${B:--1}" -ge 0 ] && return; sleep 1; done; }
# Stopped in the middle of a download, as from the app: how long it takes, and that nothing is downloaded twice.
add big-bin /sdcard/AurelServerMedia/torrents; sleep 12; A=$(progress big.bin); T=$(date +%s)
api -X POST $Q/app/shutdown; gone 15 || fail "a stop takes more than 15 s"; T=$(($(date +%s) - T))
start_qbt; login || fail "start after a stop"; found
if [ "${B:--1}" -ge $((A - 5)) ]; then pass "a stop takes $T s: $A of 1000 were there, $B are kept"; else fail "a stop ($T s): $A of 1000 were there, $B are kept"; fi
forget
if [ -n "${COMPARE:-}" ]; then  # qBittorrent's own default, files mapped into memory, beside what the app sets
  mode() { api --data-urlencode "json={\"disk_io_type\":$1}" $Q/app/setPreferences; api -X POST $Q/app/shutdown; gone 90; start_qbt; login || fail "restart"; }  # 43 s to end with mapped files
  mode 1; big "$F/data" "internal storage, mapped"; forget; big /sdcard/AurelServerMedia/torrents "shared storage, mapped"; forget; mode 3
fi

# ---------------------------------------------------------------- a phone that kills it, and a cleared cache
add big-bin /sdcard/AurelServerMedia/torrents dlLimit=4000000; sleep 80; A=$(progress big.bin)
run kill <<< "kill -9 $(pid)"; gone 10 || fail "kill"  # from inside the app: run-as may not
as_app rm -rf cache; start_qbt; login || fail "start after a kill"; found
# It saves every minute, so at least the first 20 of the 80 seconds (150 of 1000) are there; 100 leaves room for a slow start.
if [ "${B:--1}" -ge 100 ]; then pass "a kill: $A of 1000 were there, $B are kept"; else fail "a kill: $A of 1000 were there, $B are kept"; fi
ID=$(search "after" "aurelone"); stopped "$ID" 40; [ "$(api "$Q/search/results?id=$ID" | j 'print(d["total"])')" = 2 ] && pass "search after a kill and a cleared cache" || fail "search after a kill and a cleared cache"
forget

# ---------------------------------------------------------------- the real network: trackers, DHT, https downloads
UB=https://releases.ubuntu.com/noble/; DB=https://cdimage.debian.org/debian-cd/current/amd64/bt-cd/
UBT=$(curl -fsSL $UB | grep -o 'ubuntu-[0-9.]*-live-server-amd64\.iso\.torrent' | head -1)
DBT=$(curl -fsSL $DB | grep -o 'debian-[0-9.]*-amd64-netinst\.iso\.torrent' | head -1)
BBB='magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce&tr=udp%3A%2F%2Fexplodie.org%3A6969'
for u in "$UB$UBT" "$DB$DBT" "$BBB"; do api --data-urlencode "urls=$u" --data-urlencode "savepath=$F/data" $Q/torrents/add; echo; done
for _ in $(seq 1 24); do sleep 5; N=$(api "$Q/torrents/info" | j 'print(sum(t["downloaded"] > 4 << 20 for t in d))'); [ "$N" -ge 2 ] && break; done
api "$Q/torrents/info" | j '[print(t["name"][:40], t["state"], t["downloaded"], "seeds", t["num_seeds"], "/", t["num_complete"]) for t in d]'
for h in $(api "$Q/torrents/info" | j 'print(" ".join(t["hash"] for t in d))'); do api "$Q/torrents/trackers?hash=$h" | j '[print("  ", t["url"][:60], t["status"], t["msg"]) for t in d]'; done
if [ "$N" -ge 2 ]; then pass "$N torrents download from the internet"; else fail "torrents from the internet: $N of 3"; fi
OK=$(api "$Q/torrents/info" | j 'print(" ".join(t["hash"] for t in d if t["tracker"].startswith("https")))' | wc -w)
if [ "$OK" -ge 1 ]; then pass "https trackers answer"; else fail "no https tracker answered"; fi
# From Wi-Fi to the mobile network and back in the middle of it: no restart, and nothing left that holds up the stop after it.
got() { api "$Q/torrents/info" | j 'print(sum(t["downloaded"] for t in d) >> 20)'; }
moved() { # wifi enable|disable, what happened
  local a b; sh_ svc wifi "$1"; sleep 8; a=$(got)
  for _ in $(seq 1 14); do sleep 4; b=$(got); [ "${b:-0}" -ge $((${a:-0} + 4)) ] && { pass "$2: $((b - a)) MB more"; return; }; done
  fail "$2: at ${a:-?} MB, then ${b:-?} MB"; sh_ "ip -o addr | grep -v ' lo '; dumpsys connectivity | grep -i -m3 'active default\|NetworkAgentInfo'"
}
if [ "$API" != 33 ]; then moved disable "Wi-Fi goes, the mobile network serves"; moved enable "Wi-Fi is back"; fi
T=$(date +%s); api -X POST $Q/app/shutdown; if gone 15; then pass "a stop with trackers takes $(($(date +%s) - T)) s"; else fail "a stop with trackers takes more than 15 s"; fi

# ---------------------------------------------------------------- a network whose DNS server does not answer
# Android can then take minutes over one name, and a process that ends waits for the lookups that are open (see build.sh).
"$ADB" root >/dev/null; sleep 3; timeout 60 "$ADB" wait-for-device; "$ADB" forward tcp:9092 tcp:9092 >/dev/null
sh_ "for t in iptables ip6tables; do for r in 'udp --sport 53' 'tcp --sport 53' 'tcp --sport 853'; do \$t -w -I INPUT -p \$r -j DROP; done; done"
start_qbt; if login; then pass "a start without DNS"; else fail "a start without DNS"; fi
HASH=$(api "$Q/torrents/info" | j 'print(d[0]["hash"])')
api -d "hash=$HASH" --data-urlencode "urls=$(printf 'udp://t%d.aurel.example:80/announce\n' 1 2 3 4 5 6)" $Q/torrents/addTrackers; sleep 3
T=$(date +%s); api -X POST $Q/app/shutdown; if gone 15; then T="$(($(date +%s) - T)) s"; else T=""; fi
L=$(date +%s); timeout 20 "$ADB" shell ping -c 1 t7.aurel.example >/dev/null 2>&1; L=$(($(date +%s) - L))
if [ -n "$T" ]; then pass "a stop without DNS takes $T, where one name takes $L s or more"; else fail "a stop without DNS takes more than 15 s"; fi

# ---------------------------------------------------------------- what they said
if [ "$(sh_ cat /proc/uptime | cut -d. -f1)" -lt $(($(date +%s) - BOOT)) ]; then  # the phone itself went down: what its kernel said last
  fail "the phone restarted: $(sh_ "getprop | grep -i 'boot.*reason'" | tr '\n' ' ')"
  tr -d '\r' < emulator.log | awk '{l[NR]=$0} /Linux version /{at=NR} END{for (i=(at>120?at-120:1); i<at; i++) print l[i]}' | cut -c1-200
fi
echo "===== qBittorrent"; as_app cat files/qbt.log | tail -60
as_app cat $H/.local/share/qBittorrent/logs/qbittorrent.log | cut -c1-260 | tail -80
echo "===== system"; "$ADB" logcat -d | grep -i -E "qbittorrent|python3|avc: *denied.*$PKG|PhantomProcess|SIGSYS|seccomp" | tail -40
if [ -n "$SYMBOLS" ] && "$ADB" logcat -d | grep -q "pc .*qbittorrent-nox"; then  # a crash: name its functions
  gunzip -c "$SYMBOLS" > symbols
  "$ADB" logcat -d | grep -o "pc [0-9a-f]* *[^ ]*qbittorrent-nox" | awk '{print "0x"$2}' | head -40 \
    | "$(ls "${ANDROID_NDK_LATEST_HOME:-$ANDROID_NDK_HOME}"/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-symbolizer)" --obj=symbols --demangle --no-inlines | grep -v '^$' | paste - - | cut -c1-220
fi
result "Android API $API"
