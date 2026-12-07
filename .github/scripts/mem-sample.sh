#!/usr/bin/env bash
set -euo pipefail
# Samples swap and Java RSS every 10 s into $1 until killed. Summary: mem-sample.sh summary $1
if [[ "${1:-}" == summary ]]; then
  awk -F, 'NR==1{s0=$2} {if($2>ms)ms=$2; if($3>mj)mj=$3; if(min==""||$4<min)min=$4}
    END{printf "mem: swap start %d MB, peak %d MB; peak java RSS %d MB; min free %d MB; %d samples\n", s0, ms, mj, min, NR}' "$2"
  exit 0
fi
out="$1"
echo "hw.memsize MB: $(( $(sysctl -n hw.memsize) / 1048576 ))" >&2
while true; do
  swap=$(sysctl -n vm.swapusage | sed -E 's/.*used = ([0-9.]+)M.*/\1/')
  free=$(vm_stat | awk '/Pages free|Pages inactive|Pages speculative/{gsub("\\.","",$NF); n+=$NF} END{print int(n*16384/1048576)}')
  java=$(ps -Ao rss,command | awk '/[j]ava/{n+=$1} END{print int(n/1024)}')
  echo "$(date +%s),${swap%.*},${java},${free}" >> "$out"
  sleep 10
done
