#!/usr/bin/env bash
# Downloads the Release iosArm64 framework that the "framework" job of apple.yml uploaded as
# ios-relfw-<fingerprint> and unpacks it where the Xcode build phase expects it. Prints
# "found=true" to GITHUB_OUTPUT on success; otherwise "found=false" and the caller compiles in place.
#
# Needs GH_TOKEN (actions: read), GITHUB_REPOSITORY. Usage: ci-fetch-prebuilt-framework.sh <fingerprint>
set -euo pipefail
cd "$(dirname "$0")/.."

fp="${1:?fingerprint}"
name="ios-relfw-${fp}"
repo="${GITHUB_REPOSITORY}"
destination=composeApp/build/bin/iosArm64/releaseFramework

emit() { echo "$1" >> "${GITHUB_OUTPUT:-/dev/null}"; }
summary() { echo "$1" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"; }

download() {
  local id="$1" temp status
  temp="$(mktemp -d "${TMPDIR:-/tmp}/relfw.XXXXXX")"
  gh api "repos/${repo}/actions/artifacts/${id}/zip" > "${temp}/artifact.zip" \
    && unzip -q "${temp}/artifact.zip" -d "${temp}" \
    && rm -rf "${destination}" \
    && mkdir -p "${destination}" \
    && tar -xzf "${temp}/framework.tar.gz" -C "${destination}" \
    && [[ -f "${destination}/ComposeApp.framework/ComposeApp" ]] \
    && status=0 || status=$?
  rm -rf "${temp}"
  return "${status}"
}

id="$(gh api "repos/${repo}/actions/artifacts?name=${name}&per_page=10" \
  --jq '[.artifacts[] | select(.expired == false)][0].id // empty')"
if [[ -z "${id}" ]]; then
  rm -rf "${destination}"
  summary "iOS framework: FULL COMPILE (${name} has no artifact)."
  emit "found=false"
  exit 0
fi

# A listed artifact that cannot be downloaded or unpacked fails the job: the raw error stays in the log, one retry.
# The second call is the last command of the || list, so errexit applies to it.
download "${id}" || { echo "Download failed, retrying once." >&2; sleep 10; download "${id}"; }
summary "iOS framework: PREBUILT (${name}, artifact ${id}); the Gradle compile is skipped."
shasum -a 256 "${destination}/ComposeApp.framework/ComposeApp"
emit "found=true"
