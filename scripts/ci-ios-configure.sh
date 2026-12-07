#!/usr/bin/env bash
# Shared by mobile-release.yml and ios-framework-prebuild.yml so both compile the Release
# framework with identical runtime properties and Gradle settings.
# Needs RELEASE_PROPERTIES_BASE64; optional CONTRIBUTIONS_URL, NUVIO_IOS_PHASE_PROFILE and the
# NUVIO_GRADLE_JVMARGS / KOTLIN_DAEMON_JVMARGS / NUVIO_KOTLIN_NATIVE_JVMARGS settings.
set -euo pipefail
cd "$(dirname "$0")/.."

printf '%s' "${RELEASE_PROPERTIES_BASE64}" | base64 --decode > local.properties
# sed -i differs between BSD and GNU, so filter through a temp file (this also runs on Linux).
sed -E '/^[[:space:]]*(sdk\.dir|NUVIO_RELEASE_STORE_FILE)[[:space:]]*=/d' local.properties > local.properties.filtered
mv local.properties.filtered local.properties
if [[ -n "${CONTRIBUTIONS_URL:-}" ]]; then
  printf 'CONTRIBUTIONS_URL=%s\n' "${CONTRIBUTIONS_URL}" >> local.properties
fi

gradle_user_home="${GRADLE_USER_HOME:-${HOME}/.gradle}"
mkdir -p "${gradle_user_home}"
{
  echo "org.gradle.jvmargs=${NUVIO_GRADLE_JVMARGS}"
  echo "kotlin.daemon.jvmargs=${KOTLIN_DAEMON_JVMARGS}"
  echo "kotlin.native.jvmArgs=${NUVIO_KOTLIN_NATIVE_JVMARGS}"
  echo "org.gradle.parallel=false"
  echo "org.gradle.workers.max=1"
  echo "kotlin.native.disableCompilerDaemon=true"
  case "${NUVIO_IOS_PHASE_PROFILE:-skip-both}" in
    full) disable_phases="" ;;
    skip-static-init) disable_phases="RemoveRedundantCallsToStaticInitializersPhase" ;;
    skip-devirtualization) disable_phases="DevirtualizationAnalysis,Devirtualization" ;;
    *) disable_phases="DevirtualizationAnalysis,Devirtualization,RemoveRedundantCallsToStaticInitializersPhase" ;;
  esac
  if [[ -n "${disable_phases}" ]]; then
    echo "nuvio.ios.releaseDisablePhases=${disable_phases}"
  fi
} >> "${gradle_user_home}/gradle.properties"
cat "${gradle_user_home}/gradle.properties"

# Local Gradle build cache in a directory the workflow saves/restores (NUVIO_BUILD_CACHE_DIR; unset = Gradle default).
# org.gradle.caching=true is already set in gradle.properties; the directory is the only thing set here.
if [[ -n "${NUVIO_BUILD_CACHE_DIR:-}" ]]; then
  mkdir -p "${NUVIO_BUILD_CACHE_DIR}" "${gradle_user_home}/init.d"
  cat > "${gradle_user_home}/init.d/nuvio-build-cache.gradle" <<'GRADLE'
settings.buildCache {
    local {
        directory = new File(System.getenv('NUVIO_BUILD_CACHE_DIR'))
    }
}
GRADLE
  cat "${gradle_user_home}/init.d/nuvio-build-cache.gradle"
fi
