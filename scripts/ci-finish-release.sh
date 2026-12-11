#!/usr/bin/env bash
# Last step of the IPA run: put the IPA on the GitHub release of the tag. First come, first released: the Android run
# does the same with its APKs, and whichever finishes first creates the release. The tag must already exist on origin
# (--verify-tag): workflows never create tags.
#   release exists, draft or published   upload the IPA (--clobber); mode publish also publishes a draft
#   release does not exist               create it with the IPA (published in mode publish, draft in mode draft);
#                                        if the other run created it meanwhile ("already exists"), upload instead
# Env: GH_TOKEN, GITHUB_REPOSITORY. Usage:
#   ci-finish-release.sh <tag> <mode: draft|publish> <ipa-file> <notes-file> <channel: stable|beta|nightly>
set -euo pipefail

tag="${1:?tag}"; mode="${2:?mode}"; ipa="${3:?ipa file}"; notes="${4:?notes file}"; channel="${5:?channel}"
repo="${GITHUB_REPOSITORY:?}"
[[ "${mode}" == "draft" || "${mode}" == "publish" ]] || { echo "::error::Unsupported mode ${mode}"; exit 1; }
[[ -f "${ipa}" && "${ipa}" == *.ipa ]] || { echo "::error::IPA not found: ${ipa}"; exit 1; }
[[ -f "${notes}" ]] || { echo "::error::Release notes not found: ${notes}"; exit 1; }

# Prints "draft" or "published"; status 2 when the release does not exist. Only "release not found" means absent.
release_state() {
  local out
  if out="$(gh release view "${tag}" --repo "${repo}" --json isDraft --jq 'if .isDraft then "draft" else "published" end' 2>&1)"; then
    printf '%s\n' "${out}"
  elif [[ "${out}" == *"release not found"* ]]; then
    return 2
  else
    echo "gh release view ${tag} failed: ${out}" >&2
    return 1
  fi
}

create_release() {
  local args=("${tag}" --repo "${repo}" --verify-tag --title "${tag}" --notes-file "${notes}")
  [[ "${mode}" == "draft" ]] && args+=(--draft)
  if [[ "${channel}" == "beta" || "${channel}" == "nightly" ]]; then
    # A pre-release is never "latest": stable users of /releases/latest must not see it.
    args+=(--prerelease --latest=false)
  fi
  # Same title as ci-publish-assets.sh, so the release looks the same whichever run creates it.
  [[ "${channel}" == "nightly" ]] && args[5]="Nightly ${tag#v}"
  gh release create "${args[@]}" "${ipa}"
}

state=0
current="$(release_state)" || state=$?
if (( state == 1 )); then
  exit 1
elif (( state == 2 )); then
  if err="$(create_release 2>&1)"; then
    echo "Created release ${tag} with the IPA (${mode})."
    exit 0
  elif [[ "${err}" == *"already exists"* ]]; then
    echo "The Android run created ${tag} first; uploading into it."
    current="$(release_state)"
  else
    echo "gh release create ${tag} failed: ${err}" >&2
    exit 1
  fi
fi

gh release upload "${tag}" --repo "${repo}" --clobber "${ipa}"
echo "Uploaded the IPA to the ${current} release ${tag}."
if [[ "${current}" == "draft" && "${mode}" == "publish" ]]; then
  gh release edit "${tag}" --repo "${repo}" --draft=false
  echo "Published ${tag}."
fi
