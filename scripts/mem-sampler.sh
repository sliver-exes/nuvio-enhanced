#!/usr/bin/env bash
# Samples memory every 30 s until killed: free pages, swap, and the biggest processes by RSS.
# Usage: scripts/mem-sampler.sh <logfile> &
log="${1:-mem-samples.log}"
page=$(sysctl -n hw.pagesize)
while true; do
    free=$(vm_stat | awk -v p="$page" '/Pages free|Pages speculative/ {gsub("\\.","",$NF); s+=$NF} END {printf "%d", s*p/1048576}')
    swap=$(sysctl -n vm.swapusage | awk '{print $6}')
    top1=$(ps -Ao rss=,comm= | sort -rn | awk 'NR<=3 {n=split($0,a,"/"); printf "%dMB:%s ", $1/1024, a[n]}')
    echo "$(date -u +%H:%M:%S) free_mb=${free} swap_used=${swap} top=${top1}" >> "$log"
    sleep 30
done
