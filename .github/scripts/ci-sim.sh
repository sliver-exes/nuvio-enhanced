#!/usr/bin/env bash
# The simulations (sim.yml), one job: Nuvio's real rclone, download/archive, and Trakt/addon/search/web-resolver code
# against real or local test servers.
#   1. rclone 1.76.0 (checksum verified), the fixture remotes and an rcd on localhost with --tpslimit 12
#   2. zip and p7zip, the archive fixtures (ci-dl-sim-fixtures.sh)
#   3. one Gradle run of the host tests under features.rclone.sim, features.sim.dl and features.sim.svc
#   4. a per-test result list (name and pass, skip or fail) from the JUnit XML, in the log and the job summary
# Every rclone call carries --tpslimit 12. Needs LOCAL_PROPERTIES_BASE64. Every exit code is checked.
set -euo pipefail
cd "$(dirname "$0")/../.."
root="$(pwd)"
export LC_ALL=C.UTF-8
export NUVIO_SIM_SVC=1

# ---- 1. rclone -------------------------------------------------------------------------------------------------------
version=1.76.0
# SHA-256 of rclone-v1.76.0-linux-amd64.zip, from https://downloads.rclone.org/v1.76.0/SHA256SUMS
zip_sha256=b00f00b3266c3764413afe599d3ec316f6f43b3e0ea8a0bc1d186d2133e46df7
port=5572

rwork="${RUNNER_TEMP:-$(mktemp -d)}/rclone-sim"
rm -rf "${rwork}"
mkdir -p "${rwork}"
curl -sSfL --retry 3 -o "${rwork}/rclone.zip" "https://downloads.rclone.org/v${version}/rclone-v${version}-linux-amd64.zip"
echo "${zip_sha256}  ${rwork}/rclone.zip" | sha256sum -c -
unzip -q -o "${rwork}/rclone.zip" -d "${rwork}"
rclone="${rwork}/rclone-v${version}-linux-amd64/rclone"
"${rclone}" version --tpslimit 12

"${root}/scripts/rclone-sim/fixtures.sh" "${rwork}/fx" "${rclone}"

"${rclone}" rcd --rc-addr "127.0.0.1:${port}" --rc-no-auth --tpslimit 12 --config "${rwork}/fx/rclone.conf" > "${rwork}/rcd.log" 2>&1 &
rcd_pid=$!
trap 'kill "${rcd_pid}" 2>/dev/null || true' EXIT

ready=0
for _ in $(seq 1 30); do
  if curl -sSf -X POST -H 'Content-Type: application/json' -d '{}' "http://127.0.0.1:${port}/core/version" > /dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
if [[ "${ready}" != 1 ]]; then
  echo "::error::rclone rcd did not come up"
  cat "${rwork}/rcd.log"
  exit 1
fi

mkdir -p build/rclone-sim
: > "${rwork}/report.txt"
{
  echo "url=http://127.0.0.1:${port}"
  echo "dir=${rwork}/fx"
  echo "report=${rwork}/report.txt"
  echo "bin=${rclone}"
} > build/rclone-sim/env.properties


# ---- 2. downloads and archives ---------------------------------------------------------------------------------------
dwork="${RUNNER_TEMP:-$(mktemp -d)}/dl-sim"
rm -rf "${dwork}"
mkdir -p "${dwork}"

if ! command -v zip > /dev/null || ! { command -v 7z > /dev/null || command -v 7za > /dev/null || command -v 7zz > /dev/null; }; then
  for attempt in 1 2 3; do
    sudo apt-get update -qq && sudo apt-get install -y -qq zip p7zip-full && break
    echo "apt attempt ${attempt} failed"
    sleep 5
  done
fi
"${root}/.github/scripts/ci-dl-sim-fixtures.sh" "${dwork}/fx"

mkdir -p build/dl-sim
: > "${dwork}/report.txt"
{
  echo "dir=${dwork}/fx"
  echo "report=${dwork}/report.txt"
} > build/dl-sim/env.properties


# ---- 3. services -----------------------------------------------------------------------------------------------------
svc_report=composeApp/build/sim-svc/report.txt
rm -rf composeApp/build/sim-svc
mkdir -p composeApp/build/sim-svc
: > "${svc_report}"

mkdir -p ~/.gradle
{
  echo 'org.gradle.caching=true'
  echo 'org.gradle.configuration-cache=true'
  echo 'org.gradle.configuration-cache.problems=warn'
  echo 'systemProp.org.gradle.internal.repository.max.tentatives=6'
  echo 'systemProp.org.gradle.internal.repository.initial.backoff=1000'
  echo 'systemProp.org.gradle.internal.http.connectionTimeout=60000'
  echo 'systemProp.org.gradle.internal.http.socketTimeout=120000'
} >> ~/.gradle/gradle.properties

printf '%s' "${LOCAL_PROPERTIES_BASE64:?LOCAL_PROPERTIES_BASE64 is not set}" | base64 --decode > local.properties
sed -i -E '/^[[:space:]]*(sdk\.dir|NUVIO_RELEASE_STORE_FILE)[[:space:]]*=/d' local.properties

if ! grep -Eq '^[[:space:]]*TRAKT_CLIENT_ID[[:space:]]*=[[:space:]]*[^[:space:]]' local.properties; then
  printf '\nTRAKT_CLIENT_ID=sim-client-id\n' >> local.properties
fi

jvmargs="-Xmx5g -Xms512m -Dfile.encoding=UTF-8 -XX:MaxMetaspaceSize=1g -XX:+UseParallelGC"

# -Pkotlin.incremental=false: the restored build state can break the incremental compile (run 52124849677: "Incremental
# compilation failed: The following FqNames can't be derived from DirtyData"); this job compiles from the task inputs.
# --rerun: never an up-to-date or cached "pass" from an earlier run; the tests read servers and fixtures that are not Gradle inputs.
rm -rf composeApp/build/test-results
gradle_status=0
.github/scripts/retry-on-network.sh ./gradlew :composeApp:testAndroidHostTest --rerun \
  --tests 'com.nuvio.app.features.rclone.sim.*' \
  --tests 'com.nuvio.app.features.sim.dl.*' \
  --tests 'com.nuvio.app.features.sim.svc.*' \
  --parallel \
  -Pnuvio.android.distribution=full \
  -Pnuvio.abis=arm64-v8a \
  -Dorg.gradle.jvmargs="${jvmargs}" \
  -Pkotlin.compiler.execution.strategy=in-process \
  -Pkotlin.incremental=false \
  --stacktrace || gradle_status=$?

# ---- 4. report -------------------------------------------------------------------------------------------------------
python3 .github/scripts/sim-report.py composeApp/build/test-results \
  rclone=com.nuvio.app.features.rclone.sim. dl=com.nuvio.app.features.sim.dl. svc=com.nuvio.app.features.sim.svc. \
  || report_status=$?
for f in "${rwork}/report.txt" "${dwork}/report.txt" "${svc_report}"; do
  [[ -s "${f}" ]] || continue
  echo "::group::KnownBug lines ${f}"
  cat "${f}"
  echo "::endgroup::"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    { echo '### known bugs that still reproduce'; echo '```'; cat "${f}"; echo '```'; } >> "${GITHUB_STEP_SUMMARY}"
  fi
done
if (( gradle_status != 0 )); then
  echo "::error::the simulation tests failed (status ${gradle_status}); rcd log tail follows."
  tail -n 40 "${rwork}/rcd.log"
  exit 1
fi
exit "${report_status:-0}"
