#!/usr/bin/env bash
# Release IPA in two timed steps: the K/N Release framework link, then xcodebuild with that framework copied in
# (NUVIO_PREBUILT_FRAMEWORK, see the "Compile Kotlin Framework" phase). Keeps the vm_stat/load monitor running
# for the whole build. Usage: ci-ios-release.sh [ipa-version]   (needs the runtime properties from ci-ios-configure.sh)
set -euo pipefail
cd "$(dirname "$0")/.."

(
  while sleep 60; do
    echo "::group::Build resources $(date -u '+%Y-%m-%dT%H:%M:%SZ')"
    uptime
    vm_stat
    ps -Ao pid,etime,%cpu,rss,command -r | sed -n 1,12p
    echo "::endgroup::"
  done
) &
monitor_pid=$!
trap 'if kill -0 "${monitor_pid}" 2>/dev/null; then kill "${monitor_pid}"; fi' EXIT

started=${SECONDS}
mark() { echo "TIMING ${1}: $(( SECONDS - started )) s since start"; }

echo "::group::Kotlin/Native Release framework link"
gradle_log="$(mktemp "${TMPDIR:-/tmp}/nuvio-link.XXXXXX")"
NUVIO_IOS_DISTRIBUTION=full ./gradlew :composeApp:linkReleaseFrameworkIosArm64 --build-cache --console=plain 2>&1 | tee "${gradle_log}"
echo "::endgroup::"
# The klibs should come FROM-CACHE (compileKotlinIosArm64) or run (cinterops are not cacheable). Print what happened.
echo "::group::Task outcomes (FROM-CACHE / UP-TO-DATE are reuse)"
grep -E '^> Task .*(cinterop|compileKotlinIosArm64|linkReleaseFrameworkIosArm64)' "${gradle_log}" || test $? -eq 1
grep -cE '^> Task .*compileKotlinIosArm64.*(FROM-CACHE|UP-TO-DATE)' "${gradle_log}" || test $? -eq 1
echo "::endgroup::"
rm -f "${gradle_log}"
mark "framework link done"

NUVIO_PREBUILT_FRAMEWORK=1 ./scripts/build-ios-ipa.sh "$@"
mark "xcodebuild and package done"
