#!/usr/bin/env bash
# Run a command; if it fails with a transient network error, run it once more.
# Real compile or test failures are never retried.
# Usage: scripts/ci/retry-on-network.sh <command> [args...]
set -u

log="$(mktemp)"
trap 'rm -f "$log"' EXIT

transient='Could not resolve|Could not GET|Could not HEAD|Connection reset|Read timed out|Connect timed out|Remote host terminated|Premature end of Content-Length|Received status code 50[234]|status code 50[234]|50[234] (Bad Gateway|Service Unavailable|Gateway Time-out)|android-all.*(download|resolve|fetch)|(download|resolve|fetch).*android-all|Failed to (download|fetch).*robolectric|robolectric.*(UnknownHostException|SocketException|SSLException)'
real='^e: |Compilation error|Compilation failed|Execution failed for task .*:compile'

run() { "$@" 2>&1 | tee "$log"; return "${PIPESTATUS[0]}"; }

run "$@"
rc=$?
[ "$rc" -eq 0 ] && exit 0

if grep -Eq "$real" "$log"; then
  echo "retry-on-network: real build failure (rc=$rc), not retrying" >&2
  exit "$rc"
fi
if ! grep -Eiq "$transient" "$log"; then
  echo "retry-on-network: no transient network error in log (rc=$rc), not retrying" >&2
  exit "$rc"
fi

echo "retry-on-network: transient network error (rc=$rc), retrying once in 20s" >&2
sleep "${RETRY_DELAY:-20}"
run "$@"
exit $?
