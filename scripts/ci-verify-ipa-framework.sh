#!/usr/bin/env bash
# Checks that the built IPA carries the Kotlin framework and the Compose resources.
# ComposeApp is a static framework, so its objects are linked into the app executable; the check
# looks for the framework's Objective-C class symbols there and falls back to Kotlin package strings.
# Usage: ci-verify-ipa-framework.sh <ipa> <ComposeApp.framework>
set -euo pipefail

ipa="${1:?ipa}"
framework="${2:?framework}"
binary="${framework}/ComposeApp"
[[ -f "${binary}" ]] || { echo "Framework binary missing: ${binary}" >&2; exit 1; }

work="$(mktemp -d "${TMPDIR:-/tmp}/ipa-verify.XXXXXX")"
trap 'rm -rf "${work}"' EXIT
unzip -q "${ipa}" -d "${work}"
app="$(find "${work}/Payload" -maxdepth 1 -type d -name '*.app' | head -n 1)"
executable="${app}/$(/usr/libexec/PlistBuddy -c 'Print :CFBundleExecutable' "${app}/Info.plist")"

echo "Framework binary: $(shasum -a 256 "${binary}" | cut -c1-16) $(stat -f %z "${binary}") bytes"
echo "App executable:   $(stat -f %z "${executable}") bytes"

nm -gU "${binary}" | awk '$NF ~ /^_OBJC_CLASS_\$_ComposeApp/ { print $NF }' | sort -u > "${work}/framework-classes.txt"
nm -gU "${executable}" | awk '{ print $NF }' | sort -u > "${work}/app-symbols.txt"
framework_classes="$(wc -l < "${work}/framework-classes.txt" | tr -d ' ')"
matched="$(comm -12 "${work}/framework-classes.txt" "${work}/app-symbols.txt" | wc -l | tr -d ' ')"
strings -a "${executable}" > "${work}/strings.txt"
# grep -c exits 1 when it counts 0 matches; any other status is a real failure.
strings_hits="$(grep -c 'com\.nuvio\.app\.' "${work}/strings.txt" || test $? -eq 1)"
echo "ComposeApp classes in framework: ${framework_classes}; found in the app executable: ${matched}; Kotlin package strings: ${strings_hits}"
if [[ "${matched}" == 0 && "${strings_hits}" == 0 ]]; then
  echo "The Kotlin framework is not inside the IPA executable." >&2
  exit 1
fi

resources="$(find "${app}" -type d \( -name compose-resources -o -name composeResources \) | head -n 1)"
if [[ -z "${resources}" ]]; then
  echo "The IPA has no compose-resources directory." >&2
  exit 1
fi
echo "Compose resources: ${resources#"${work}"/} ($(find "${resources}" -type f | wc -l | tr -d ' ') files)"
