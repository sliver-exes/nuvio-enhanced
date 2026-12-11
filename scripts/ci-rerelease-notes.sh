#!/usr/bin/env bash
# Notes the new build on the release a re-release (v1.2.3-r2) replaced the assets of. Both platform runs call this,
# so it is idempotent. With a curated docs/release-notes/v<version>.md the body becomes that file plus the
# "Updated build N." line; without one, the line is appended to the current body unless it is already there.
# Env: GH_TOKEN, GITHUB_REPOSITORY. Usage: ci-rerelease-notes.sh <tag> <build number>
set -euo pipefail

tag="${1:?tag}"; build="${2:?build number}"
repo="${GITHUB_REPOSITORY:?}"
line="Updated build ${build}."
curated="docs/release-notes/${tag}.md"

body="$(gh release view "${tag}" --repo "${repo}" --json body --jq .body)"
if [[ -f "${curated}" ]]; then
  new_body="$(printf '%s\n\n%s' "$(cat "${curated}")" "${line}")"
elif grep -qxF "${line}" <<< "${body}"; then
  echo "The notes of ${tag} already say: ${line}"
  exit 0
else
  new_body="$(printf '%s\n\n%s' "${body%$'\n'}" "${line}")"
fi
if [[ "${new_body}" == "${body}" ]]; then
  echo "The notes of ${tag} are already up to date."
  exit 0
fi
printf '%s\n' "${new_body}" | gh release edit "${tag}" --repo "${repo}" --notes-file -
echo "Set the notes of ${tag}: ${line}"
