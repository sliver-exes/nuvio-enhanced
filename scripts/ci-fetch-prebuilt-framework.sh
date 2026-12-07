#!/usr/bin/env bash
# Looks for the Release iosArm64 framework that ios-framework-prebuild.yml uploaded as
# ios-relfw-<fingerprint>. If a prebuild for that fingerprint is still running, waits for it
# (at most WAIT_MINUTES). On success the framework is unpacked where the Xcode build phase expects it
# and "found=true" goes to GITHUB_OUTPUT; otherwise "found=false" and the caller compiles as before.
#
# Needs GH_TOKEN (actions: read), GITHUB_REPOSITORY. Usage: ci-fetch-prebuilt-framework.sh <fingerprint>
set -uo pipefail
cd "$(dirname "$0")/.."

fp="${1:?fingerprint}"
name="ios-relfw-${fp}"
repo="${GITHUB_REPOSITORY}"
wait_minutes="${WAIT_MINUTES:-120}"
deadline=$(( $(date +%s) + wait_minutes * 60 ))
destination=composeApp/build/bin/iosArm64/releaseFramework

emit() { echo "$1" >> "${GITHUB_OUTPUT:-/dev/null}"; }
summary() { echo "$1" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"; }

artifact_id() {
  gh api "repos/${repo}/actions/artifacts?name=${name}&per_page=10" \
    --jq '[.artifacts[] | select(.expired == false)][0].id // empty' 2>/dev/null
}

# 0 when a prebuild that is (or may be) for this fingerprint is queued or running. A run whose plan job
# has not finished yet does not name its fingerprint, so it counts as a possible match.
prebuild_running() {
  local status run
  for status in queued in_progress; do
    for run in $(gh api "repos/${repo}/actions/workflows/ios-framework-prebuild.yml/runs?status=${status}&per_page=30" \
        --jq '.workflow_runs[].id' 2>/dev/null); do
      if gh api "repos/${repo}/actions/runs/${run}/jobs?per_page=30" \
          --jq ".jobs[] | select(.status != \"completed\") | select((.name | contains(\"${fp}\")) or (.name | contains(\"\${{\")) or .name == \"Plan\") | .name" \
          2>/dev/null | grep -q .; then
        echo "Prebuild run ${run} is ${status} for ${fp} (or has not named it yet)."
        return 0
      fi
    done
  done
  return 1
}

download() {
  local id="$1" temp
  temp="$(mktemp -d "${TMPDIR:-/tmp}/relfw.XXXXXX")"
  gh api "repos/${repo}/actions/artifacts/${id}/zip" > "${temp}/artifact.zip" \
    && unzip -q "${temp}/artifact.zip" -d "${temp}" \
    && rm -rf "${destination}" \
    && mkdir -p "$(dirname "${destination}")" \
    && tar -xzf "${temp}/framework.tar.gz" -C "$(dirname "${destination}")" \
    && [[ -f "${destination}/ComposeApp.framework/ComposeApp" ]]
  local status=$?
  rm -rf "${temp}"
  return "${status}"
}

reason=""
while true; do
  id="$(artifact_id)"
  if [[ -n "${id}" ]]; then
    if download "${id}" || { echo "Download failed, retrying once."; sleep 10; download "${id}"; }; then
      summary "iOS framework: PREBUILT (${name}, artifact ${id}); the Gradle compile is skipped."
      shasum -a 256 "${destination}/ComposeApp.framework/ComposeApp"
      emit "found=true"
      exit 0
    fi
    reason="artifact ${id} could not be downloaded or unpacked"
    break
  fi
  if ! prebuild_running; then
    reason="no prebuilt framework for ${fp} and no prebuild running"
    break
  fi
  if (( $(date +%s) >= deadline )); then
    reason="prebuild still running after ${wait_minutes} min"
    break
  fi
  echo "Waiting for the prebuild of ${fp} ($(date -u '+%H:%M:%SZ'))."
  sleep 60
done

rm -rf "${destination}"
summary "iOS framework: FULL COMPILE (${reason})."
emit "found=false"
