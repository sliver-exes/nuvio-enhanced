#!/usr/bin/env bash
# Downloads the Release iosArm64 framework that the "framework" job of apple.yml uploaded as
# ios-relfw-<fingerprint> and unpacks it where the Xcode build phase expects it. Prints
# "found=true" to GITHUB_OUTPUT on success; otherwise "found=false" and the caller compiles in place.
#
# Needs GH_TOKEN (actions: read), GITHUB_REPOSITORY. Usage: ci-fetch-prebuilt-framework.sh <fingerprint>
set -uo pipefail
cd "$(dirname "$0")/.."

fp="${1:?fingerprint}"
name="ios-relfw-${fp}"
repo="${GITHUB_REPOSITORY}"
destination=composeApp/build/bin/iosArm64/releaseFramework

emit() { echo "$1" >> "${GITHUB_OUTPUT:-/dev/null}"; }
summary() { echo "$1" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"; }

download() {
  local id="$1" temp
  temp="$(mktemp -d "${TMPDIR:-/tmp}/relfw.XXXXXX")"
  gh api "repos/${repo}/actions/artifacts/${id}/zip" > "${temp}/artifact.zip" \
    && unzip -q "${temp}/artifact.zip" -d "${temp}" \
    && rm -rf "${destination}" \
    && mkdir -p "${destination}" \
    && tar -xzf "${temp}/framework.tar.gz" -C "${destination}" \
    && [[ -f "${destination}/ComposeApp.framework/ComposeApp" ]]
  local status=$?
  rm -rf "${temp}"
  return "${status}"
}

id="$(gh api "repos/${repo}/actions/artifacts?name=${name}&per_page=10" \
  --jq '[.artifacts[] | select(.expired == false)][0].id // empty' 2>/dev/null)"
if [[ -n "${id}" ]] && { download "${id}" || { echo "Download failed, retrying once."; sleep 10; download "${id}"; }; }; then
  summary "iOS framework: PREBUILT (${name}, artifact ${id}); the Gradle compile is skipped."
  shasum -a 256 "${destination}/ComposeApp.framework/ComposeApp"
  emit "found=true"
  exit 0
fi

rm -rf "${destination}"
summary "iOS framework: FULL COMPILE (${name} missing or not downloadable)."
emit "found=false"
