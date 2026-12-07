#!/usr/bin/env bash
# Last step of the IPA run: attach the IPA to the DRAFT release the Android run created, check that the draft holds
# exactly the three public files (armeabi-v7a APK, arm64-v8a APK, IPA), and only then publish it.
# A release without all three stays a draft and the job fails.
#
# Waits at most WAIT_SECONDS (default 180) for the Android run's draft and both APKs; no other retry.
# Env: GH_TOKEN, GITHUB_REPOSITORY. Usage: ci-finish-release.sh <tag> <mode: draft|publish> <ipa-file>
#   draft: attach and verify, leave the draft.   publish: attach, verify, publish (draft=false).
set -euo pipefail

tag="${1:?tag}"; mode="${2:?mode}"; ipa="${3:?ipa file}"
repo="${GITHUB_REPOSITORY:?}"
wait_seconds="${WAIT_SECONDS:-180}"
[[ "${mode}" == "draft" || "${mode}" == "publish" ]] || { echo "::error::Unsupported mode ${mode}"; exit 1; }
[[ -f "${ipa}" && "${ipa}" == *.ipa ]] || { echo "::error::IPA not found: ${ipa}"; exit 1; }

deadline=$(( SECONDS + wait_seconds ))

# Prints the asset names of the release, one per line; status 2 when the release does not exist yet.
asset_names() {
  local out
  if out="$(gh release view "${tag}" --repo "${repo}" --json assets,isDraft --jq 'if .isDraft then .assets[].name else error("release is not a draft") end' 2>&1)"; then
    printf '%s\n' "${out}"
  elif [[ "${out}" == *"release not found"* ]]; then
    return 2
  else
    echo "gh release view ${tag} failed: ${out}" >&2
    return 1
  fi
}

# Number of lines of $2 that match the regex $1 (awk exits 0 even when nothing matches).
count_matching() { awk -v pattern="$1" '$0 ~ pattern { n++ } END { print n + 0 }' <<< "$2"; }

has_apks() {
  grep -q -- '-armeabi-v7a-release\.apk$' <<< "$1" && grep -q -- '-arm64-v8a-release\.apk$' <<< "$1"
}

# Bounded wait for the draft with both APKs (the APK run ends long before the IPA run, so this normally passes at once).
while true; do
  status=0
  names="$(asset_names)" || status=$?
  if (( status == 0 )) && has_apks "${names}"; then
    break
  fi
  if (( status == 1 )); then
    exit 1
  fi
  if (( SECONDS >= deadline )); then
    echo "::error::No draft release ${tag} with both APKs (armeabi-v7a, arm64-v8a) within ${wait_seconds} s. Nothing was published."
    exit 1
  fi
  echo "Waiting for the Android run's draft release ${tag} (APKs so far: $(count_matching '[.]apk$' "${names}"))."
  sleep 15
done

gh release upload "${tag}" --repo "${repo}" --clobber "${ipa}"

names="$(asset_names)"
count="$(count_matching '.' "${names}")"
apk7="$(count_matching '-armeabi-v7a-release[.]apk$' "${names}")"
apk8="$(count_matching '-arm64-v8a-release[.]apk$' "${names}")"
ipas="$(count_matching '[.]ipa$' "${names}")"
echo "Draft ${tag} assets: ${count} (v7a ${apk7}, v8a ${apk8}, ipa ${ipas})"
printf '%s\n' "${names}"
if [[ "${count}" != 3 || "${apk7}" != 1 || "${apk8}" != 1 || "${ipas}" != 1 ]]; then
  echo "::error::Release ${tag} must hold exactly 3 files (one armeabi-v7a APK, one arm64-v8a APK, one IPA); it has ${count}. It stays a draft."
  exit 1
fi

if [[ "${mode}" == "publish" ]]; then
  gh release edit "${tag}" --repo "${repo}" --draft=false
  echo "Published ${tag} with all 3 files."
else
  echo "Mode draft: ${tag} verified and left as a draft."
fi
