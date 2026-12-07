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
NUVIO_IOS_DISTRIBUTION=full ./gradlew :composeApp:linkReleaseFrameworkIosArm64 --build-cache
echo "::endgroup::"
mark "framework link done"

NUVIO_PREBUILT_FRAMEWORK=1 ./scripts/build-ios-ipa.sh "$@"
mark "xcodebuild and package done"
