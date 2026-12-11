#!/usr/bin/env bash
# Shared "prepare" step of the Android and Apple workflows: decides what the run is for, reads the
# version, validates the release state and writes release-notes.md.
#
# Env: PLATFORM (android|apple), GH_TOKEN, INPUT_MODE, INPUT_CHANNEL, INPUT_VERSION (optional, a label in the run name), EXCLUDE_COMMITS, NOTES_FROM,
#      RELEASE_PROPERTIES_BASE64, RELEASE_KEYSTORE_BASE64 (android only), DEFAULT_BRANCH,
#      plus the usual GITHUB_* variables. Writes mode/channel/tag/version/app_version to GITHUB_OUTPUT.
#
# Channels: stable, beta (pre-release) and nightly (pre-release, Android and iPhone; version <MARKETING>-nightly-<N> by default, see ci-nightly-format.sh).
# Modes: test-build (artifact only), dry-run (validate only), ipa-dry (apple: IPA artifact only,
# nothing published), prebuild (apple: framework only), draft, publish.
#   android: v* -> publish (v3.4.0-r2 re-releases v3.4.0: see below); test/* -> test-build
#   apple:   v* and ipa/* -> publish (v3.4.0-nightly-N and ipa/v3.4.0-nightly-N-rM: nightly channel) (attach IPA, publish only when the draft holds all 3 files); ipa-dry/* -> ipa-dry; test-ipa/* -> test-build; next/main -> prebuild
#   A -rN suffix (v3.4.0-r2, ipa/v3.4.0-r2) names a re-run of an existing release. For ipa/* it is an IPA-only re-run; for v* it
#   rebuilds both platforms under the same version, replaces the assets of the existing release and notes the new build.
#   a branch push only prebuilds (apple); android never prepares one.
set -euo pipefail

platform="${PLATFORM:?android or apple}"
ref="${GITHUB_REF_NAME}"
sha="${GITHUB_SHA}"
channel="${INPUT_CHANNEL:-stable}"
default_mode=""

if [[ "${GITHUB_REF_TYPE}" == "tag" ]]; then
  case "${ref}" in
    v*) default_mode=publish ;;
    ipa/*) default_mode=publish ;;
    ipa-dry/*) default_mode=ipa-dry ;;
    test/*|test-ipa/*) default_mode=test-build ;;
  esac
elif [[ "${platform}" == "apple" ]]; then
  default_mode=prebuild
fi
# The release tag a tag ref stands for. A tag name can't be reused or nested, so a re-run is v1.2.3-r2 (both
# platforms) or ipa/v1.2.3-r2 (IPA only; also ipa-dry/v1.2.3-r2, ipa/v1.2.3-nightly-4-r2): drop the prefix and the -rN.
release_ref="${ref}"
rerun=false
input_version="${INPUT_VERSION:-}"
if [[ "${GITHUB_REF_TYPE}" == "tag" ]]; then
  release_ref="${release_ref#ipa-dry/}"
  release_ref="${release_ref#ipa/}"
  release_ref="${release_ref%%/*}"
elif [[ -n "${input_version}" ]]; then
  # A branch dispatch with version 1.2.3-rN dry-runs the re-release of v1.2.3 (the branch name never carries the suffix).
  release_ref="v${input_version}"
fi
if [[ "${GITHUB_REF_TYPE}" == "tag" || -n "${input_version}" ]] && [[ "${release_ref}" =~ ^(.+)-r[0-9]+$ ]]; then
  release_ref="${BASH_REMATCH[1]}"
  rerun=true
  [[ "${GITHUB_REF_TYPE}" == "tag" ]] || input_version="${release_ref#v}"
fi
# v1.2.3-rN re-releases v1.2.3: the same release gets new assets (the ipa/ run only replaces the IPA).
rerelease=false
[[ "${rerun}" == true && ( "${ref}" == v* || "${GITHUB_REF_TYPE}" == "branch" ) ]] && rerelease=true
# A pushed nightly tag (v3.4.0-nightly-2), or the IPA re-run of one, is always the nightly channel.
# shellcheck source=scripts/ci-nightly-format.sh
source "$(dirname "${BASH_SOURCE[0]}")/ci-nightly-format.sh"
nightly_re="^v[0-9]+\\.[0-9]+\\.[0-9]+-${NIGHTLY_WORD}[.-][0-9]+$"
if [[ "${GITHUB_REF_TYPE}" == "tag" && "${release_ref}" =~ ${nightly_re} ]]; then
  channel=nightly
fi
mode="${INPUT_MODE:-${default_mode}}"
if [[ -z "${mode}" ]]; then
  echo "Nothing to prepare for ${GITHUB_REF_TYPE} ${ref}." >&2
  exit 1
fi

out() { echo "$1=$2" >> "${GITHUB_OUTPUT}"; }
out mode "${mode}"
out channel "${channel}"

if [[ "${mode}" == "prebuild" ]]; then
  exit 0
fi

# --- version ---------------------------------------------------------------------------------
xcconfig_value() {
  sed -nE "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*([^[:space:]#]+).*\$/\\1/p" iosApp/Configuration/Version.xcconfig | sed -n 1p
}
xcconfig_version="$(xcconfig_value MARKETING_VERSION)"
build="$(xcconfig_value CURRENT_PROJECT_VERSION)"
tag=""
version=""
if [[ "${GITHUB_REF_TYPE}" == "tag" && "${ref}" == test/* ]]; then
  app_version="${ref#test/}-${sha::7}"
  out app_version "${app_version}"
  out version "${app_version}"
  out tag ""
  echo "Test build ${app_version}."
  exit 0
fi

metadata="$(RELEASE_CHANNEL="${channel}" ./scripts/release-metadata.sh "${sha}")"
meta() { sed -n "s/^$1=//p" <<< "${metadata}"; }
if [[ -n "${input_version}" && "${input_version}" != "$(meta version)" ]]; then
  echo "The version input ${input_version} is in the run name but Version.xcconfig at this commit says $(meta version)." >&2
  exit 1
fi
# release-metadata.sh prints the tag without the leading v (2.0.0, 2.0.0-beta); our git tags are v2.0.0 and v2.0.0-beta.
meta_tag="v$(meta tag)"

if [[ "${GITHUB_REF_TYPE}" == "tag" && "${ref}" != test-ipa/* ]]; then
  release_tag="${release_ref}"
  if [[ ! "${release_tag}" =~ ^v[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?$ && ! "${release_tag}" =~ ${nightly_re} ]]; then
    echo "Tag ${ref} is not a version tag like v1.1.0, v1.1.0-nightly-1 or ipa/v1.1.0." >&2
    exit 1
  fi
  # A nightly version carries a counter (3.4.0-nightly-3) that Version.xcconfig does not: compare the base only.
  expected_version="$(meta version)"
  [[ "${channel}" == "nightly" ]] && expected_version="${xcconfig_version}"
  expected_base="${release_tag#v}"
  [[ "${channel}" == "nightly" ]] && expected_base="${expected_base%%-*}"
  if [[ ( "${ref}" == ipa/* || "${ref}" == ipa-dry/* || "${rerelease}" == true ) && "${expected_base}" != "${expected_version}" ]]; then
    echo "Version.xcconfig at this commit does not match ${release_tag}." >&2
    exit 1
  fi
  tag="${release_tag}"
  version="${release_tag#v}"
elif [[ "${GITHUB_REF_TYPE}" == "tag" ]]; then
  # test-ipa/<label>: unsigned test IPA at the project version
  tag=""
  version="${xcconfig_version}"
else
  tag="${meta_tag}"
  version="$(meta version)"
fi

if [[ "${mode}" == "test-build" || "${mode}" == "ipa-dry" && "${GITHUB_REF_TYPE}" == "branch" ]]; then
  app_version="${xcconfig_version}-dev-${sha::7}"
elif [[ "${mode}" == "test-build" ]]; then
  app_version="${xcconfig_version}-${sha::7}"
else
  app_version="${version}"
fi
out tag "${tag:-${meta_tag}}"
out version "${version}"
out rerelease "${rerelease}"
out build "${build}"
if [[ "${channel}" == "stable" ]]; then prerelease=false; make_latest=true; else prerelease=true; make_latest=false; fi
echo "Resolved: channel=${channel} mode=${mode} version=${version} tag=${tag:-${meta_tag}} prerelease=${prerelease} make_latest=${make_latest}"
out app_version "${app_version}"

# For a test-build or branch dry-run the IPA keeps the project version (build-ios-ipa.sh checks it).
if [[ "${mode}" == "test-build" ]]; then
  out version "${xcconfig_version}"
  out ipa_version ""
else
  out ipa_version "${version}"
fi

# --- release state ------------------------------------------------------------------------------
release_tag="${tag:-${meta_tag}}"
event="${EVENT_NAME:-${GITHUB_EVENT_NAME}}"
if [[ "${event}" == "workflow_dispatch" && "${GITHUB_REF_TYPE}" != "branch" ]]; then
  echo "Releases must be dispatched from a branch, not ${GITHUB_REF_TYPE}." >&2
  exit 1
fi
if [[ "${GITHUB_REF_TYPE}" == "tag" ]]; then
  echo "Tag ${ref} was pushed: releasing it as ${release_tag}."
elif [[ "${mode}" == "draft" || "${mode}" == "publish" ]]; then
  if [[ "${ref}" != "${DEFAULT_BRANCH}" ]]; then
    echo "Mode '${mode}' releases an existing tag, so it must be dispatched from the default branch (${DEFAULT_BRANCH})." >&2
    echo "Use mode 'test-build' to build '${ref}' without tagging." >&2
    exit 1
  fi
else
  echo "Mode '${mode}' on branch '${ref}': no tag or release will be created."
fi

# Workflows never create tags: a draft or publish run needs the tag to be on origin already (pushed by hand), and
# fails here, in seconds, instead of at the end of the build when gh release create is refused.
if [[ "${mode}" == "draft" || "${mode}" == "publish" ]]; then
  tag_status=0
  tag_out="$(git ls-remote --exit-code --tags origin "refs/tags/${release_tag}" 2>&1)" || tag_status=$?
  if (( tag_status == 2 )); then
    echo "Tag ${release_tag} does not exist on origin. Push it first (git tag ${release_tag} <commit> && git push origin ${release_tag}); workflows never create tags." >&2
    exit 1
  elif (( tag_status != 0 )); then
    echo "git ls-remote for ${release_tag} failed (status ${tag_status}): ${tag_out}" >&2
    exit 1
  fi
  echo "Tag ${release_tag} exists on origin."
fi
if [[ "${mode}" == "draft" || "${mode}" == "publish" || "${mode}" == "dry-run" ]]; then
  # First come, first released: the Apple run may have created the release (IPA only) before this run, so an existing
  # release is fine. Only a release that already holds APKs means this version was released by Android already.
  # A re-release replaces the assets of a release that must be there; the APK guard below does not apply to it.
  if [[ "${rerelease}" == true ]]; then
    if ! api_out="$(gh api "repos/${GITHUB_REPOSITORY}/releases/tags/${release_tag}" --jq '.tag_name' 2>&1)"; then
      echo "${ref} re-releases ${release_tag}, but its GitHub release cannot be read: ${api_out}" >&2
      exit 1
    fi
    echo "Re-release: build ${build} replaces the assets of the existing release ${release_tag}."
  elif [[ "${platform}" == "android" ]]; then
    # Only HTTP 404 means there is no release yet; any other gh error fails with its raw message.
    if api_out="$(gh api "repos/${GITHUB_REPOSITORY}/releases/tags/${release_tag}" --jq '[.assets[].name | select(endswith(".apk"))] | length' 2>&1)"; then
      if [[ "${api_out}" != "0" ]]; then
        echo "The GitHub release for ${release_tag} already holds ${api_out} APK(s)." >&2
        exit 1
      fi
    elif [[ "${api_out}" != *"HTTP 404"* ]]; then
      echo "gh api releases/tags/${release_tag} failed: ${api_out}" >&2
      exit 1
    fi
  fi

  changed_files="$(git diff --name-only "$(meta current_bump)..$(meta release_commit)")"
  # grep -v exits 1 when every file is allowed; any other status is a real failure.
  unexpected_changes="$(
    grep -Ev '^(\.github/(workflows|scripts)/.*|\.github/ios-runner\.txt|store(-beta)?\.json|scripts/(build-ios-ipa|generate-release-notes|prepare-ios-dependencies|release-metadata|ci-[a-z-]+|ios-framework-fingerprint)\.sh|scripts/update-store-source\.py)$' <<< "${changed_files}" \
      || test $? -eq 1
  )"
  if [[ -n "${unexpected_changes}" ]]; then
    echo "The version bump must be the final application change before release." >&2
    echo "Unexpected files changed after the bump:" >&2
    echo "${unexpected_changes}" >&2
    exit 1
  fi
fi

if [[ "${mode}" != "ipa-dry" && "${mode}" != "dry-run" ]]; then
  required_secrets=(RELEASE_PROPERTIES_BASE64)
  [[ "${platform}" == "android" ]] && required_secrets+=(RELEASE_KEYSTORE_BASE64)
  missing=()
  for secret_name in "${required_secrets[@]}"; do
    [[ -n "${!secret_name:-}" ]] || missing+=("${secret_name}")
  done
  if (( ${#missing[@]} > 0 )); then
    printf 'Missing required release secrets: %s\n' "${missing[*]}" >&2
    exit 1
  fi
fi

# --- release notes ------------------------------------------------------------------------------
if [[ "${mode}" == "test-build" ]]; then
  exit 0
fi
notes_from="$(printf '%s' "${NOTES_FROM:-}" | tr -d '[:space:]')"
if [[ -z "${notes_from}" ]]; then
  # No v* tag before the commit is the only accepted failure; any other git error is printed and fails.
  if describe_out="$(git describe --tags --abbrev=0 --match 'v*' "${sha}^" 2>&1)"; then
    notes_from="${describe_out}"
  elif [[ "${describe_out}" == *"No names found"* || "${describe_out}" == *"No tags can describe"* ]]; then
    notes_from=""
  else
    echo "git describe failed: ${describe_out}" >&2
    exit 1
  fi
fi
if [[ -n "${notes_from}" ]]; then
  range="${notes_from}..${sha}"
  echo "Release notes start after ${notes_from}."
else
  range="${sha}"
  echo "No earlier v* tag found; listing the whole history."
fi

curated="docs/release-notes/v$(meta version).md"
if [[ -f "${curated}" ]]; then
  echo "Using curated notes from ${curated}."
  cp "${curated}" release-notes.md
elif [[ "${channel}" == "nightly" ]]; then
  printf '%s\n' \
    "Early test build of ${xcconfig_version} for Android and iPhone. It can contain bugs." \
    "" \
    "Install it over the current app. To get the next nightly builds, set the update channel to Nightly in Settings > About." > release-notes.md
else
  exclude="$(printf '%s' "${EXCLUDE_COMMITS:-}" | tr ',' ' ')"
  git log "${range}" --no-merges --format='%h %s' | while read -r hash subject; do
    skip=0
    for ex in ${exclude}; do
      [[ "${hash}" == "${ex:0:7}"* || "${ex}" == "${hash}"* ]] && skip=1
    done
    case "${subject}" in
      "bump version"*|"chore(store)"*) skip=1 ;;
    esac
    (( skip )) || printf -- '- %s\n' "${subject}"
  done > release-notes.md
fi

if [[ ! -s release-notes.md ]]; then
  if [[ "${mode}" == "ipa-dry" || "${mode}" == "dry-run" ]]; then
    echo "- No release-note commits in this range (${mode})." > release-notes.md
  else
    echo "No release-note commits were found." >&2
    exit 1
  fi
fi

{
  echo "## $(meta version) release notes"
  echo
  cat release-notes.md
} >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
