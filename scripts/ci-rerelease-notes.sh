#!/usr/bin/env bash
# Notes the new build on the release a re-release (v1.2.3-r2) replaced the assets of. Both platform runs call this,
# so it is idempotent: a line that is already there is not added again.
# Env: GH_TOKEN, GITHUB_REPOSITORY. Usage: ci-rerelease-notes.sh <tag> <build number>
set -euo pipefail

tag="${1:?tag}"; build="${2:?build number}"
repo="${GITHUB_REPOSITORY:?}"
line="Updated build ${build}."

body="$(gh release view "${tag}" --repo "${repo}" --json body --jq .body)"
if grep -qxF "${line}" <<< "${body}"; then
  echo "The notes of ${tag} already say: ${line}"
  exit 0
fi
printf '%s\n\n%s\n' "${body%$'\n'}" "${line}" | gh release edit "${tag}" --repo "${repo}" --notes-file -
echo "Added to the notes of ${tag}: ${line}"
