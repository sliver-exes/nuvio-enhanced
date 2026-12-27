#!/usr/bin/env bash
# The downloads and archives simulation (dl-sim.yml): Nuvio's real download and archive code against a local HTTP test
# server (started by the tests) and archives generated here.
#   1. zip and p7zip from apt
#   2. the fixtures (ci-dl-sim-fixtures.sh), the oracle of every byte comparison
#   3. the host tests of composeApp/src/androidHostTest/.../features/sim/dl
# Needs LOCAL_PROPERTIES_BASE64. Every exit code is checked.
set -euo pipefail
cd "$(dirname "$0")/../.."
root="$(pwd)"
export LC_ALL=C.UTF-8

work="${RUNNER_TEMP:-$(mktemp -d)}/dl-sim"
rm -rf "${work}"
mkdir -p "${work}"

if ! command -v zip > /dev/null || ! { command -v 7z > /dev/null || command -v 7za > /dev/null || command -v 7zz > /dev/null; }; then
  for attempt in 1 2 3; do
    sudo apt-get update -qq && sudo apt-get install -y -qq zip p7zip-full && break
    echo "apt attempt ${attempt} failed"
    sleep 5
  done
fi
"${root}/.github/scripts/ci-dl-sim-fixtures.sh" "${work}/fx"

mkdir -p build/dl-sim
: > "${work}/report.txt"
{
  echo "dir=${work}/fx"
  echo "report=${work}/report.txt"
} > build/dl-sim/env.properties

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

# --rerun: never an up-to-date or cached "pass" from an earlier run; the tests read fixtures that are not a Gradle input.
gradle_status=0
.github/scripts/retry-on-network.sh ./gradlew :composeApp:testAndroidHostTest --rerun \
  --tests 'com.nuvio.app.features.sim.dl.*' \
  --parallel \
  -Pnuvio.android.distribution=full \
  -Pnuvio.abis=arm64-v8a \
  -Dorg.gradle.jvmargs="${jvmargs}" \
  -Pkotlin.compiler.execution.strategy=in-process \
  --stacktrace || gradle_status=$?

echo "::group::KnownBug report (see SIM-B.md)"
cat "${work}/report.txt"
echo "::endgroup::"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  {
    echo "### downloads and archives simulation: known bugs that still reproduce"
    echo '```'
    cat "${work}/report.txt"
    echo '```'
  } >> "${GITHUB_STEP_SUMMARY}"
fi
if (( gradle_status != 0 )); then
  echo "::error::the downloads and archives simulation tests failed (status ${gradle_status})."
  exit 1
fi
