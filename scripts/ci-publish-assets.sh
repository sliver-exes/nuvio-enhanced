#!/usr/bin/env bash
# Adds files to the GitHub release of a tag, creating the release if it is not there yet.
# The Android and Apple workflows both call this for the same v* tag and finish in either order,
# so it uploads when the release exists and creates it otherwise (retrying if the other run won).
#
# Env: GH_TOKEN, GITHUB_REPOSITORY. Usage:
#   ci-publish-assets.sh <tag> <target> <notes-file> <mode: draft|publish> <channel: stable|beta> <files...>
set -euo pipefail

tag="${1:?tag}"; target="${2:?target}"; notes="${3:?notes file}"; mode="${4:?mode}"; channel="${5:?channel}"
shift 5
files=("$@")
(( ${#files[@]} > 0 )) || { echo "No files to publish." >&2; exit 1; }
repo="${GITHUB_REPOSITORY}"

for attempt in 1 2 3 4; do
  # Only "release not found" means the release is absent; any other gh error fails with its raw message.
  if view_error="$(gh release view "${tag}" --repo "${repo}" 2>&1 >/dev/null)"; then
    release_exists=true
  elif [[ "${view_error}" == *"release not found"* ]]; then
    release_exists=false
  else
    echo "gh release view ${tag} failed: ${view_error}" >&2
    exit 1
  fi
  if [[ "${release_exists}" == true ]]; then
    gh release upload "${tag}" --repo "${repo}" --clobber "${files[@]}"
    echo "Uploaded ${#files[@]} file(s) to the existing release ${tag}."
    exit 0
  fi
  args=("${tag}" --repo "${repo}" --target "${target}" --title "${tag}" --notes-file "${notes}")
  [[ "${mode}" == "draft" ]] && args+=(--draft)
  [[ "${channel}" == "beta" ]] && args+=(--prerelease)
  if gh release create "${args[@]}" "${files[@]}"; then
    echo "Created release ${tag} with ${#files[@]} file(s)."
    exit 0
  fi
  echo "Release create failed (attempt ${attempt}); the other pipeline may have created it. Retrying." >&2
  sleep 20
done
exit 1
