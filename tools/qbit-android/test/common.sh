# Shared by emulator.sh and arm64.sh: the checks' bookkeeping and qBittorrent's Web API as Aurel Server uses it.
FAILED=()
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*"; FAILED+=("$*"); }
result() { # label
  echo "===== $1: ${#FAILED[@]} failed"
  [ ${#FAILED[@]} = 0 ] || { printf 'FAIL: %s\n' "${FAILED[@]}"; return 1; }
}

PW=aurel-test-$RANDOM; CJ=$PWD/cookies; Q=http://127.0.0.1:9092/api/v2
conf() { python3 - "$PW" <<'PY'
# What Aurel Server writes (QBit.conf).
import base64, hashlib, os, sys
salt = os.urandom(16); b = lambda x: base64.b64encode(x).decode()
key = hashlib.pbkdf2_hmac("sha512", sys.argv[1].encode(), salt, 100000, 64)
print(f"""[WebUI]
Enabled=true
Address=*
Port=9092
LocalHostAuth=true
Username="aurel"
Password_PBKDF2="@ByteArray({b(salt)}:{b(key)})"
MaxAuthenticationFailCount=10
BanDuration=60

[LegalNotice]
Accepted=true

[BitTorrent]
Session\\DiskIOType=SimplePreadPwrite
Session\\SaveResumeDataInterval=1
Session\\ShutdownTimeout=10""")
PY
}
api() { curl -fsS --max-time 20 -b "$CJ" -H "Referer: http://127.0.0.1:9092/" "$@"; }
j() { python3 -c "import json,sys; d=json.load(sys.stdin); $1"; }
login() {
  for _ in $(seq 1 60); do
    rm -f "$CJ"
    curl -s --max-time 10 -c "$CJ" -H "Referer: http://127.0.0.1:9092/" --data-urlencode username=aurel --data-urlencode "password=$PW" $Q/auth/login >/dev/null
    grep -q SID "$CJ" 2>/dev/null && return 0; sleep 1
  done
  return 1
}
progress() { api "$Q/torrents/info" | j "print(next((int(t['progress']*1000) for t in d if t['name']=='$1'), -1))"; }
complete() { # name seconds
  for _ in $(seq 1 "$2"); do [ "$(progress "$1")" = 1000 ] && return 0; sleep 1; done
  api "$Q/torrents/info" | j "[print({k:t[k] for k in ('name','state','progress','dlspeed','save_path')}) for t in d]"; return 1
}
forget() { for h in $(api "$Q/torrents/info" | j "print(' '.join(t['hash'] for t in d))"); do api -d "hashes=$h" -d deleteFiles=true $Q/torrents/delete; done; sleep 3; }
plugins() { # count url...: installs them and waits until that many are there
  local n=$1 k=0; shift
  api --data-urlencode "sources=$(IFS='|'; echo "$*")" $Q/search/installPlugin
  for _ in $(seq 1 60); do k=$(api $Q/search/plugins | j 'print(len(d))'); [ "$k" -ge "$n" ] && break; sleep 1; done
  if [ "$k" -ge "$n" ]; then pass "$k search plugins installed"; else fail "search plugins: $k of $n"; fi
}
search() { api -d pattern="$1" -d category=all -d "plugins=$2" $Q/search/start | j 'print(d["id"])'; }
stopped() { for _ in $(seq 1 "$2"); do [ "$(api "$Q/search/status?id=$1" | j 'print(d[0]["status"])')" = Stopped ] && return 0; sleep 1; done; return 1; }
hits() { api "$Q/search/results?id=$1" | j 'print(len(d["results"]), sum("https True" in r["fileName"] for r in d["results"]))'; }
