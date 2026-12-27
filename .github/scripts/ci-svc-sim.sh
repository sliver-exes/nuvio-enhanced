#!/usr/bin/env bash
# The HTTP-tier simulation (svc-sim.yml): Nuvio's real Trakt, addon, search, stream and web-resolver code against local mock
# servers that the tests start themselves (composeApp/src/androidHostTest/.../sim/svc). Nothing external is started here.
#   - the Trakt tests need a Trakt client id in the build; this adds a dummy one to local.properties when there is none,
#     and NUVIO_SIM_SVC=1 makes a blank id an error instead of a skip;
#   - the KnownBug lines the tests write to composeApp/build/sim-svc/report.txt are printed and added to the job summary.
# Needs LOCAL_PROPERTIES_BASE64. Every exit code is checked.
set -euo pipefail
cd "$(dirname "$0")/../.."
export LC_ALL=C.UTF-8
export NUVIO_SIM_SVC=1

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

report=composeApp/build/sim-svc/report.txt
rm -rf composeApp/build/sim-svc
mkdir -p composeApp/build/sim-svc
: > "${report}"

jvmargs="-Xmx5g -Xms512m -Dfile.encoding=UTF-8 -XX:MaxMetaspaceSize=1g -XX:+UseParallelGC"

# --rerun: never an up-to-date or cached "pass" from an earlier run; the tests talk to servers that are not Gradle inputs.
gradle_status=0
.github/scripts/retry-on-network.sh ./gradlew :composeApp:testAndroidHostTest --rerun \
  --tests 'com.nuvio.app.features.sim.svc.*' \
  --parallel \
  -Pnuvio.android.distribution=full \
  -Pnuvio.abis=arm64-v8a \
  -Dorg.gradle.jvmargs="${jvmargs}" \
  -Pkotlin.compiler.execution.strategy=in-process \
  --stacktrace || gradle_status=$?

echo "::group::KnownBug report (see SIM-C.md)"
cat "${report}"
echo "::endgroup::"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  {
    echo "### service simulation (Trakt, search, addons, web resolver): known bugs that still reproduce"
    echo '```'
    cat "${report}"
    echo '```'
  } >> "${GITHUB_STEP_SUMMARY}"
fi
if (( gradle_status != 0 )); then
  echo "::error::the service simulation tests failed (status ${gradle_status})"
  exit 1
fi
