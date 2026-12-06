#!/usr/bin/env bash
# Vendor extra icons from material-icons-extended 1.7.3 (AndroidX Compose Material Icons,
# Apache-2.0). Files are copied unchanged, headers kept.
# Usage: tools/add-icon.sh Filled.Download Rounded.Share AutoMirrored.Rounded.Backspace
set -euo pipefail

version=1.7.3
url="https://repo1.maven.org/maven2/org/jetbrains/compose/material/material-icons-extended/${version}/material-icons-extended-${version}-sources.jar"
root="$(cd "$(dirname "$0")/.." && pwd -P)"
dest="${root}/composeApp/src/commonMain/kotlin/androidx/compose/material/icons"
in_jar="commonMain/androidx/compose/material/icons"

if (( $# == 0 )); then
    echo "usage: $0 Style.Name [Style.Name ...]  (e.g. Filled.Download, AutoMirrored.Rounded.Backspace)" >&2
    exit 1
fi

work="$(mktemp -d "${TMPDIR:-/tmp}/add-icon.XXXXXX")"
trap 'rm -rf "${work}"' EXIT
curl -sfL --max-time 180 -o "${work}/src.jar" "${url}"

missing=()
entries=()
for name in "$@"; do
    # AutoMirrored.Rounded.Foo -> automirrored/rounded/Foo.kt ; Filled.Foo -> filled/Foo.kt
    path="$(printf '%s' "${name}" | awk -F. '{
        if (NF == 3 && tolower($1) == "automirrored") printf "automirrored/%s/%s", tolower($2), $3;
        else if (NF == 2) printf "%s/%s", tolower($1), $2;
        else exit 1 }')" || { missing+=("${name}"); continue; }
    entries+=("${path}")
done
for path in "${entries[@]}"; do
    unzip -l "${work}/src.jar" "${in_jar}/${path}.kt" >/dev/null 2>&1 || missing+=("${path}")
done
if (( ${#missing[@]} )); then
    echo "Not found in material-icons-extended ${version}: ${missing[*]}" >&2
    exit 1
fi
for path in "${entries[@]}"; do
    mkdir -p "${dest}/$(dirname "${path}")"
    unzip -p "${work}/src.jar" "${in_jar}/${path}.kt" > "${dest}/${path}.kt"
    echo "vendored ${path}.kt"
done
