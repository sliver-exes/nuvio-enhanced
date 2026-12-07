#!/usr/bin/env bash
# First step of the ipa job: print the VM, fail if it is the small kind, and size the Kotlin/Native heap
# (exported to the next steps as NUVIO_KOTLIN_NATIVE_JVMARGS through GITHUB_ENV).
# Heap (ESTIMATE, see notes/ipa30.md): half of RAM, between 4 and 7 GiB. 14 GiB gives 7 GiB; the frontend peak
# was 4.7-6.3 GB RSS under -Xmx9216M (run 47558917075), and the clang++ link peak of 8.1 GB needs the rest.
# DRY_RUN=1 (the push-time dry run in apple.yml) only skips the RAM requirement; the heap is sized the same way.
set -euo pipefail

sysctl -n hw.memsize hw.ncpu
sysctl vm.swapusage
memsize="$(sysctl -n hw.memsize)"
if (( memsize < 13 * 1024 * 1024 * 1024 )); then
  if [[ "${DRY_RUN:-}" == 1 ]]; then
    echo "::notice::Dry run: runner has $(( memsize / 1048576 )) MiB RAM; the real ipa job needs at least 13 GiB and is not affected here."
  else
    echo "::error::Runner has $(( memsize / 1048576 )) MiB RAM, need at least 13 GiB (macos-26-intel has 14 GB). The K/N link peaks at 8.1 GB (run 47558917075); smaller VMs swap-thrashed (runs 47639846230, 47672491495, 47750710235)."
    exit 1
  fi
fi
heap_mib=$(( memsize / 1048576 / 2 ))
if (( heap_mib > 7168 )); then heap_mib=7168; fi
if (( heap_mib < 4096 )); then heap_mib=4096; fi
echo "Kotlin/Native heap: ${heap_mib} MiB"
echo "NUVIO_KOTLIN_NATIVE_JVMARGS=-Xmx${heap_mib}M -XX:+UseG1GC" >> "${GITHUB_ENV}"
