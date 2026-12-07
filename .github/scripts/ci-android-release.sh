#!/usr/bin/env bash
# The Gradle command that builds the release APKs, shared by the apk job (real build on the box) and the push-time
# dry run in android.yml, so a wrong task name, flag or property fails in the same way in both.
# Usage: ci-android-release.sh <gradle task> <comma separated abis> [more gradle flags]
# Needs APP_VERSION. DRY_RUN=1 adds --dry-run: Gradle configures every project and resolves the task graph, runs nothing.
set -euo pipefail
cd "$(dirname "$0")/../.."

task="${1:?gradle task}"
abis="${2:?abis}"
shift 2

dry_run_flag=""
if [[ "${DRY_RUN:-}" == 1 ]]; then dry_run_flag="--dry-run"; fi

.github/scripts/retry-on-network.sh ./gradlew "${task}" \
  -Pnuvio.app.versionName="${APP_VERSION:?APP_VERSION is not set}" \
  -Pnuvio.abis="${abis}" \
  -x lintVitalAnalyzeFullRelease \
  -x lintVitalReportFullRelease \
  -x lintVitalFullRelease \
  --stacktrace \
  ${dry_run_flag:+"${dry_run_flag}"} \
  "$@"
