#!/usr/bin/env bash
# The body of the push check, shared by check.yml and check-seed.yml so both build the same task graph and
# leave the same warm state (build dirs, configuration cache, Gradle build cache) for the cache save.
#   1. Gradle network/runtime properties and local.properties
#   2. actionlint + shellcheck in the background
#   3. one Gradle call (--parallel): compile the Android app and run the host tests
#   4. the release-APK --dry-run on the same warm daemon (Gradle's --dry-run covers a whole invocation, so it
#      cannot share the call that really runs the compile and the tests)
# Needs LOCAL_PROPERTIES_BASE64. Every exit code is checked, none is swallowed.
set -euo pipefail
cd "$(dirname "$0")/../.."

mkdir -p ~/.gradle
{
  echo 'org.gradle.caching=true'
  echo 'org.gradle.configuration-cache=true'
  echo 'org.gradle.configuration-cache.problems=warn'
  echo 'systemProp.org.gradle.internal.repository.max.retries=6'
  echo 'systemProp.org.gradle.internal.repository.initial.backoff=1000'
  echo 'systemProp.org.gradle.internal.http.connectionTimeout=60000'
  echo 'systemProp.org.gradle.internal.http.socketTimeout=120000'
} >> ~/.gradle/gradle.properties

printf '%s' "${LOCAL_PROPERTIES_BASE64:?LOCAL_PROPERTIES_BASE64 is not set}" | base64 --decode > local.properties
sed -i -E '/^[[:space:]]*(sdk\.dir|NUVIO_RELEASE_STORE_FILE)[[:space:]]*=/d' local.properties

jvmargs="-Xmx5g -Xms512m -Dfile.encoding=UTF-8 -XX:MaxMetaspaceSize=1g -XX:+UseParallelGC"

lint_log="${RUNNER_TEMP:-/tmp}/lint.log"
./.github/scripts/ci-lint.sh > "${lint_log}" 2>&1 &
lint_pid=$!

gradle_status=0
.github/scripts/retry-on-network.sh ./gradlew :androidApp:compileFullDebugKotlin :composeApp:testAndroidHostTest \
  --parallel \
  -Pnuvio.android.distribution=full \
  -Pnuvio.abis=arm64-v8a \
  -Dorg.gradle.jvmargs="${jvmargs}" \
  -Pkotlin.compiler.execution.strategy=in-process \
  --stacktrace || gradle_status=$?

lint_status=0
wait "${lint_pid}" || lint_status=$?
echo "::group::actionlint and shellcheck"
cat "${lint_log}"
echo "::endgroup::"
if (( lint_status != 0 )); then echo "::error::actionlint or shellcheck failed (status ${lint_status}), see the log above."; fi
if (( gradle_status != 0 )); then echo "::error::Gradle compile or host tests failed (status ${gradle_status})."; exit 1; fi

APP_VERSION="$(sed -nE 's/^[[:space:]]*MARKETING_VERSION[[:space:]]*=[[:space:]]*([^[:space:]#]+).*$/\1/p' iosApp/Configuration/Version.xcconfig | sed -n 1p)"
export APP_VERSION
DRY_RUN=1 ./.github/scripts/ci-android-release.sh :androidApp:assembleFullRelease arm64-v8a,armeabi-v7a \
  --parallel \
  -Dorg.gradle.jvmargs="${jvmargs}"

(( lint_status == 0 ))
