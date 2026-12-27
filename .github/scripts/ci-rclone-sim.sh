#!/usr/bin/env bash
# The rclone simulation (rclone-sim.yml): Nuvio's real rclone code against a real rclone rcd with fixture remotes.
#   1. rclone 1.76.0 linux-amd64, checksum verified
#   2. the fixture remotes (scripts/rclone-sim/fixtures.sh) and an rcd on localhost with --tpslimit 12
#   3. the host tests of composeApp/src/androidHostTest/.../rclone/sim
# Every rclone call carries --tpslimit 12. Needs LOCAL_PROPERTIES_BASE64. Every exit code is checked.
set -euo pipefail
cd "$(dirname "$0")/../.."
root="$(pwd)"
export LC_ALL=C.UTF-8

version=1.76.0
# SHA-256 of rclone-v1.76.0-linux-amd64.zip, from https://downloads.rclone.org/v1.76.0/SHA256SUMS
zip_sha256=b00f00b3266c3764413afe599d3ec316f6f43b3e0ea8a0bc1d186d2133e46df7
port=5572

work="${RUNNER_TEMP:-$(mktemp -d)}/rclone-sim"
rm -rf "${work}"
mkdir -p "${work}"
curl -sSfL --retry 3 -o "${work}/rclone.zip" "https://downloads.rclone.org/v${version}/rclone-v${version}-linux-amd64.zip"
echo "${zip_sha256}  ${work}/rclone.zip" | sha256sum -c -
unzip -q -o "${work}/rclone.zip" -d "${work}"
rclone="${work}/rclone-v${version}-linux-amd64/rclone"
"${rclone}" version --tpslimit 12

"${root}/scripts/rclone-sim/fixtures.sh" "${work}/fx" "${rclone}"

"${rclone}" rcd --rc-addr "127.0.0.1:${port}" --rc-no-auth --tpslimit 12 --config "${work}/fx/rclone.conf" > "${work}/rcd.log" 2>&1 &
rcd_pid=$!
stop_rcd() { kill "${rcd_pid}" 2>/dev/null || true; }
trap stop_rcd EXIT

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
  cat "${work}/rcd.log"
  exit 1
fi

mkdir -p build/rclone-sim
: > "${work}/report.txt"
{
  echo "url=http://127.0.0.1:${port}"
  echo "dir=${work}/fx"
  echo "report=${work}/report.txt"
  echo "unskip=${RCLONE_SIM_UNSKIP:-}"
} > build/rclone-sim/env.properties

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

jvmargs="-Xmx5g -Xms512m -Dfile.encoding=UTF-8 -XX:MaxMetaspaceSize=1g -XX:+UseParallelGC"

# --rerun: never an up-to-date or cached "pass" from an earlier run; the tests read the rcd, which is not a Gradle input.
gradle_status=0
.github/scripts/retry-on-network.sh ./gradlew :composeApp:testAndroidHostTest --rerun \
  --tests 'com.nuvio.app.features.rclone.sim.*' \
  --parallel \
  -Pnuvio.android.distribution=full \
  -Pnuvio.abis=arm64-v8a \
  -Dorg.gradle.jvmargs="${jvmargs}" \
  -Pkotlin.compiler.execution.strategy=in-process \
  --stacktrace || gradle_status=$?

echo "::group::KnownBug report (see SIM.md)"
cat "${work}/report.txt"
echo "::endgroup::"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  {
    echo "### rclone simulation: known bugs that still reproduce"
    echo '```'
    cat "${work}/report.txt"
    echo '```'
  } >> "${GITHUB_STEP_SUMMARY}"
fi
if (( gradle_status != 0 )); then
  echo "::error::the rclone simulation tests failed (status ${gradle_status}); rcd log tail follows."
  tail -n 40 "${work}/rcd.log"
  exit 1
fi
