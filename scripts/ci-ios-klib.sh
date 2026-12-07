#!/usr/bin/env bash
# Compiles the iosArm64 Kotlin/Native klibs (all cinterops and compileKotlinIosArm64) into the local Gradle build cache,
# so the release IPA job only links. Needs ci-ios-configure.sh to have run. Prints each task's outcome.
#   KotlinNativeCompile is @CacheableTask; CInteropProcess is @DisableCachingByDefault in Kotlin 2.4.10
#   (KotlinNativeTasks.kt), so the cinterops always re-run here and in the ipa job.
set -euo pipefail
cd "$(dirname "$0")/.."

log="$(mktemp "${TMPDIR:-/tmp}/nuvio-klib.XXXXXX")"
trap 'rm -f "${log}"' EXIT

NUVIO_IOS_DISTRIBUTION=full ./gradlew :composeApp:compileKotlinIosArm64 --build-cache --console=plain 2>&1 | tee "${log}"

echo "::group::Task outcomes"
# grep exits 1 when nothing matches (listed as such below); any other status is a real failure.
grep -E '^> Task .*(cinterop|compileKotlinIosArm64)' "${log}" || test $? -eq 1
echo "::endgroup::"
