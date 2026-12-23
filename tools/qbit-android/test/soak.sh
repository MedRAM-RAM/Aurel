# For looking into a fault, not part of the test: stops in the middle of a fast download, and what keeps them waiting.
# emulator.sh runs it in place of its checks when SOAK is set.
"$ADB" root; sleep 4; timeout 60 "$ADB" wait-for-device; "$ADB" forward tcp:9092 tcp:9092 >/dev/null; login
ms() { date +%s%N | cut -c1-13; }
cat > threads.sh <<'SH'
for t in /proc/$1/task/*; do
  echo "$(cut -d')' -f1 $t/stat | cut -d'(' -f2) $(cut -d')' -f2 $t/stat | cut -d' ' -f2) $(cut -d' ' -f1 $t/syscall) $(cat $t/wchan)" $(head -7 $t/stack 2>/dev/null | cut -d' ' -f2 | cut -d+ -f1)
done | grep -v "futex_wait" | cut -c1-260
grep -i 'dirty\|writeback:' /proc/meminfo | tr -s ' \n' ' '; echo
SH
"$ADB" push threads.sh /data/local/tmp/ >/dev/null
LOG=$H/.local/share/qBittorrent/logs/qbittorrent.log
for round in $(seq 1 ${ROUNDS:-6}); do
  for where in /sdcard/AurelServerMedia/torrents "$F/data"; do
    api -F "torrents=@$W/site/big-bin.torrent" -F "savepath=$where" $Q/torrents/add >/dev/null; sleep 12; A=$(progress big.bin)
    P=$(pid); T=$(ms); api -X POST $Q/app/shutdown
    while [ -n "$(pid)" ] && [ $(($(ms) - T)) -lt 120000 ]; do
      [ $(($(ms) - T)) -gt 3000 ] && { echo "  -- after $(($(ms) - T)) ms"; sh_ "sh /data/local/tmp/threads.sh $P"; sleep 3; }
      sleep 0.3
    done
    T=$(($(ms) - T)); [ -n "$(pid)" ] && { fail "round $round, $where: still there after $T ms"; sh_ kill -9 $P; sleep 5; }
    echo "round $round, ${where%%/A*}: at $A, a stop takes $T ms: $(sh_ "grep -h 'terminat\|Saving\|finished\.\|timed out\|ready to exit' $LOG | tail -4 | cut -c16-100" | sed 's/BitTorrent session//;s/qBittorrent//' | tr '\n' ' ')"
    start_qbt; login || { fail "round $round: start"; sh_ "tail -5 $LOG"; start_qbt; login; }
    forget
  done
done
