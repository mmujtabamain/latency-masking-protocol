#!/bin/bash
# Starts server (left), GUI client (right) and N adaptive bots on DISPLAY=:1. Args: port bots spatial(0/1)
root=$(cd "$(dirname "$0")/../.." && pwd)
[ -f "$HOME/sysroot/env.sh" ] && . "$HOME/sysroot/env.sh"
export DISPLAY=:1
port=${1:-8090}; bots=${2:-6}; spatial=${3:-1}
logs=${LMP_DEMO_DIR:-$(cd "$(dirname "$0")/../.." && pwd)/build/demo}/run; mkdir -p $logs
cd $root
pkill -x server 2>/dev/null; pkill -x client 2>/dev/null; pkill -x bot 2>/dev/null; sleep 0.5
sflag=""; cflag=""; bflag=""
if [ "$spatial" = 1 ]; then sflag="--spatial"; cflag="--spatial"; bflag="--spatial 1"; fi
nohup ./build/debug/server --port $port $sflag --window 0 0 900 740 > $logs/server.log 2>&1 &
sleep 3
nohup ./build/debug/client 127.0.0.1 $port $cflag ${LMP_CLIENT_ARGS:-} --connect --window 905 0 456 740 > $logs/client.log 2>&1 &
sleep 2
for i in $(seq 1 $bots); do
  nohup ./build/debug/bot --port $port --mode adaptive $bflag --script continuous --seed $i --duration 600 > $logs/bot-$i.log 2>&1 &
  sleep 0.3
done
echo started
