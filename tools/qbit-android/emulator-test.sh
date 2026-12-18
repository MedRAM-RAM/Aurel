#!/usr/bin/env bash
# Runs the x86_64 build of qbittorrent-nox on an Android emulator and checks that real torrents download:
# one saved on shared storage (/sdcard, FUSE, like the app's media folder) and one on internal storage.
# Prints qBittorrent's own log and the torrents' state, so a failure shows its cause.
set -uxo pipefail
PACK=${1:?pack dir with bin/ and lib/}
UNSTRIPPED=${2:-}
SDK=${ANDROID_HOME:?}; ADB=$SDK/platform-tools/adb
D=/data/local/tmp/q
IMG="system-images;android-34;default;x86_64"

echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules
sudo udevadm control --reload-rules && sudo udevadm trigger --name-match=kvm
yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --install "emulator" "platform-tools" "$IMG" | tail -3
ls "$SDK/system-images/android-34/default/x86_64" | head; ls -l /dev/kvm
"$SDK/emulator/emulator" -accel-check || true
export ANDROID_AVD_HOME=$HOME/.android/avd; mkdir -p "$ANDROID_AVD_HOME"
echo no | "$SDK/cmdline-tools/latest/bin/avdmanager" create avd -n qbt -k "$IMG" -d pixel --force -p "$ANDROID_AVD_HOME/qbt.avd"
ls -la "$ANDROID_AVD_HOME"
"$SDK/emulator/emulator" -avd qbt -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-snapshot \
  -memory 4096 > emulator.log 2>&1 &
if ! timeout 300 "$ADB" wait-for-device; then echo "emulator did not start"; tail -60 emulator.log; exit 1; fi
for i in $(seq 1 90); do [ "$(timeout 10 "$ADB" shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 5; done
sleep 20
"$ADB" shell getprop ro.build.version.sdk

# Real torrents: the Ubuntu server ISO (well seeded, HTTPS trackers + DHT) and Big Buck Bunny by magnet.
UB=https://releases.ubuntu.com/noble/
UBT=$(curl -fsSL $UB | grep -o 'ubuntu-[0-9.]*-live-server-amd64\.iso\.torrent' | head -1)
curl -fsSL -o ubuntu.torrent "$UB$UBT"
BBB='magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce&tr=udp%3A%2F%2Fexplodie.org%3A6969&tr=wss%3A%2F%2Ftracker.webtorrent.dev'

# The login the app writes (QBit.conf): [WebUI] group, PBKDF2 password, LocalHostAuth on. The test signs in,
# restarts qBittorrent (its settings migration has run by then) and signs in again, as the app does on every start.
PW=aurel-test-$RANDOM
mkdir -p conf && python3 - "$PW" > conf/qBittorrent.conf <<'PY'
import base64, hashlib, os, sys
salt = os.urandom(16)
key = hashlib.pbkdf2_hmac("sha512", sys.argv[1].encode(), salt, 100000, 64)
b = lambda x: base64.b64encode(x).decode()
print("[LegalNotice]\nAccepted=true\n\n[WebUI]\nEnabled=true\nAddress=*\nPort=9092\nLocalHostAuth=true")
print("HostHeaderValidation=false\nCSRFProtection=false\nUsername=\"aurel\"")
print('Password_PBKDF2="@ByteArray(%s:%s)"' % (b(salt), b(key)))
PY
cat conf/qBittorrent.conf | grep -v Password
"$ADB" shell "rm -rf $D; mkdir -p $D/home/.config/qBittorrent $D/data /sdcard/Download/qbt"
"$ADB" push "$PACK/bin" "$PACK/lib" "$D/"
"$ADB" push conf/qBittorrent.conf "$D/home/.config/qBittorrent/"
"$ADB" push /etc/ssl/certs/ca-certificates.crt "$D/cert.pem"
"$ADB" shell "chmod 755 $D/bin/qbittorrent-nox; ls -lR $D | head -20"
start_qbt() {
  # setsid + </dev/null: adb shell must not wait for the daemon's terminal.
  timeout 30 "$ADB" shell "cd $D && HOME=$D/home XDG_CONFIG_HOME=$D/home/.config XDG_DATA_HOME=$D/home/.local/share \
    XDG_CACHE_HOME=$D/home/.cache TMPDIR=$D SSL_CERT_FILE=$D/cert.pem setsid nohup ./bin/qbittorrent-nox \
    --confirm-legal-notice --webui-port=9092 < /dev/null >> $D/out.log 2>&1 &" || true
}
CJ=$PWD/cookies.txt
api() { curl -fs -b "$CJ" -H "Referer: http://127.0.0.1:9092/" "$@"; }
login() {
  rm -f "$CJ"
  for i in $(seq 1 30); do
    r=$(curl -s -c "$CJ" -H "Referer: http://127.0.0.1:9092/" -w ' HTTP %{http_code}' \
      --data-urlencode username=aurel --data-urlencode "password=$PW" $Q/auth/login)
    echo "login: $r"
    # qBittorrent 5.3 answers a good login with 204 and a SID cookie (older versions: 200 "Ok.").
    grep -q SID "$CJ" 2>/dev/null && return 0
    sleep 2
  done
  echo "RESULT: login failed"; "$ADB" shell cat $D/out.log; "$ADB" shell cat $D/home/.config/qBittorrent/qBittorrent.conf | grep -v Password
  exit 1
}
Q=http://127.0.0.1:9092/api/v2
start_qbt
"$ADB" forward tcp:9092 tcp:9092
login
api $Q/app/version; echo
echo "===== restart (second start, like every later app start)"
api -X POST $Q/app/shutdown || true
for i in $(seq 1 30); do "$ADB" shell pidof qbittorrent-nox >/dev/null 2>&1 || break; sleep 1; done
start_qbt
login
api $Q/app/preferences | python3 -c 'import json,sys; p=json.load(sys.stdin); print({k:p.get(k) for k in ["save_path","listen_port","dht","disk_io_type","current_network_interface","current_interface_address"]})'
api -F "torrents=@ubuntu.torrent" -F "savepath=/sdcard/Download/qbt" $Q/torrents/add; echo
api --data-urlencode "urls=$BBB" --data-urlencode "savepath=$D/data" $Q/torrents/add; echo
# A third torrent by https link (Qt downloads it: checks Qt's TLS with Android's CA store).
DB=https://cdimage.debian.org/debian-cd/current/amd64/bt-cd/
DBT=$(curl -fsSL $DB | grep -o 'debian-[0-9.]*-amd64-netinst\.iso\.torrent' | head -1)
api --data-urlencode "urls=$DB$DBT" --data-urlencode "savepath=$D/data" --data-urlencode "category=url" $Q/torrents/add; echo

ok=0
for i in $(seq 1 24); do
  sleep 10
  api "$Q/torrents/info" | python3 -c '
import json,sys
for t in json.load(sys.stdin):
    print(t["name"][:40], t["state"], "done=%d" % t["downloaded"], "dl=%d" % t["dlspeed"], "seeds=%d/%d" % (t["num_seeds"], t["num_complete"]), "peers=%d" % t["num_leechs"], t["save_path"])'
  api "$Q/transfer/info"; echo
  [ "$(api "$Q/torrents/info" | python3 -c 'import json,sys; ts=json.load(sys.stdin); print(sum(1 for t in ts if t["downloaded"]>4<<20) if any(t["category"]=="url" for t in ts) else 0)')" -ge 2 ] && { ok=1; break; }
done
echo "===== trackers"
for h in $(api "$Q/torrents/info" | python3 -c 'import json,sys; print(" ".join(t["hash"] for t in json.load(sys.stdin)))'); do
  api "$Q/torrents/trackers?hash=$h" | python3 -c 'import json,sys; [print(t["url"][:60], t["status"], t["msg"]) for t in json.load(sys.stdin)]'
done
echo "===== qBittorrent log"
api "$Q/log/main" | python3 -c 'import json,sys; [print(e["type"], e["message"]) for e in json.load(sys.stdin)]'
echo "===== stdout"; "$ADB" shell cat $D/out.log
"$ADB" shell "ls -la /sdcard/Download/qbt $D/data; find $D/home -maxdepth 4 | head -30"
"$ADB" logcat -d | grep -i -E "qbittorrent|avc: denied" | tail -40
# A crash: name the functions of its backtrace from the unstripped build.
if [ -n "$UNSTRIPPED" ] && "$ADB" logcat -d | grep -q "pc .*qbittorrent-nox"; then
  SYM=$(ls "${ANDROID_NDK_HOME:-$ANDROID_NDK_LATEST_HOME}"/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-symbolizer)
  "$ADB" logcat -d | grep -o "pc [0-9a-f]* *[^ ]*qbittorrent-nox" | awk '{print "0x"$2}' | head -40 \
    | "$SYM" --obj="$UNSTRIPPED" --demangle --no-inlines | grep -v "^$" | paste - - | cut -c1-220
fi
[ $ok = 1 ] && echo "RESULT: downloads work" || { echo "RESULT: downloads did not start"; exit 1; }
