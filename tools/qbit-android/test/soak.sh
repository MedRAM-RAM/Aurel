# For looking into a fault, not part of the test: only the real network, again and again, with what the kernel says.
# emulator.sh runs it in place of its checks when SOAK is set.
"$ADB" root; sleep 4; timeout 60 "$ADB" wait-for-device; "$ADB" forward tcp:9092 tcp:9092 >/dev/null; login
up() { sh_ cat /proc/uptime | cut -d. -f1; }
"$ADB" logcat -v time > logcat.txt 2>&1 &
"$ADB" shell dmesg -w > dmesg.txt 2>&1 &
sh_ 'getprop | grep -i "reason\|firstboot"; ip addr | grep "inet\|mtu"; ip route'
UB=https://releases.ubuntu.com/noble/; DB=https://cdimage.debian.org/debian-cd/current/amd64/bt-cd/
UBT=$(curl -fsSL $UB | grep -o 'ubuntu-[0-9.]*-live-server-amd64\.iso\.torrent' | head -1)
DBT=$(curl -fsSL $DB | grep -o 'debian-[0-9.]*-amd64-netinst\.iso\.torrent' | head -1)
BBB='magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&dn=Big+Buck+Bunny&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce&tr=udp%3A%2F%2Fexplodie.org%3A6969'
for round in $(seq 1 ${ROUNDS:-6}); do
  for u in "$UB$UBT" "$DB$DBT" "$BBB"; do api --data-urlencode "urls=$u" --data-urlencode "savepath=$F/data" $Q/torrents/add >/dev/null; done
  U0=$(up); for _ in $(seq 1 12); do
    sleep 2; U1=$(up)
    if [ "${U1:-0}" -lt "$U0" ]; then
      fail "round $round: the phone restarted, up ${U1:-?} s, before $U0 s"; sleep 40
      echo "----- why"; sh_ 'getprop | grep -i reason; ls -la /sys/fs/pstore /data/tombstones 2>&1 | tail -12'
      echo "----- kernel (console)"; tr -d '\r' < emulator.log | grep -n "Linux version\|panic\|BUG\|Oops\|Call Trace\|RIP" | cut -c1-200 | tail -20
      tr -d '\r' < emulator.log | awk '{l[NR]=$0} /Linux version /{at=NR} END{for (i=(at>150?at-150:1); i<at; i++) print l[i]}' | cut -c1-200
      echo "----- kernel (dmesg)"; tail -40 dmesg.txt | cut -c1-200
      echo "----- logcat"; tail -50 logcat.txt | cut -c1-220
      break 2
    fi
  done
  api "$Q/torrents/info" | j '[print("  ", t["name"][:30], t["state"], t["downloaded"], "peers", t["num_seeds"] + t["num_leechs"]) for t in d]'
  P=$(pid); T=$(date +%s); api -X POST $Q/app/shutdown
  if ! gone 5; then
    echo "----- round $round: still there after 5 s"
    sh_ "for t in /proc/$P/task/*; do echo \$(cat \$t/comm) \$(cat \$t/wchan) \$(head -c 60 \$t/syscall); done | sort | uniq -c"
    sh_ "debuggerd -b $P" | grep -v "^$\|^Cmd\|^ABI\|^Build" | cut -c1-150 | head -150
  fi
  if gone 90; then echo "round $round: a stop takes $(($(date +%s) - T)) s"; else fail "round $round: it does not end"; break; fi
  start_qbt; login || { fail "round $round: start"; break; }
  api "$Q/torrents/info" | j '[print("  ", t["name"][:30], t["state"], t["completed"] - t["downloaded_session"]) for t in d]'; forget
done
grep -a "listen\|LSD\|UPnP" <(as_app cat $H/.local/share/qBittorrent/logs/qbittorrent.log) | tail -12 | cut -c1-200
