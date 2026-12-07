#!/usr/bin/env bash
# Install the NDK the Android Gradle plugin asks for, with up to 3 download attempts and a checksum check.
# AGP's own installer failed on a corrupt zip ("Error reading Zip content from a SeekableByteChannel") and does not retry.
# Revision and SHA-1 come from the official SDK repository index, https://dl.google.com/android/repository/repository2-3.xml
# (package ndk;28.2.13676358 = android-ndk-r28c-linux.zip). Update both when AGP moves to another NDK.
set -euo pipefail

version=28.2.13676358
archive=android-ndk-r28c-linux.zip
top=android-ndk-r28c # the one top-level folder inside the zip
base_url="${NDK_BASE_URL:-https://dl.google.com/android/repository}"
sha1=a7b54a5de87fecd125a17d54f73c446199e72a64
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?ANDROID_HOME is not set}}"
dest="${sdk}/ndk/${version}"

if grep -qs "Pkg.Revision = ${version}" "${dest}/source.properties"; then
  echo "NDK ${version} is already installed."
  exit 0
fi

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

for attempt in 1 2 3; do
  rm -f "${work}/${archive}"
  if curl --fail --silent --show-error --location --connect-timeout 30 --max-time 600 \
      --output "${work}/${archive}" "${base_url}/${archive}" \
    && echo "${sha1}  ${work}/${archive}" | sha1sum --check --status; then
    mkdir -p "${sdk}/ndk" "${work}/extracted"
    rm -rf "${dest}"
    unzip -q "${work}/${archive}" -d "${work}/extracted"
    mv "${work}/extracted/${top}" "${dest}"
    echo "Installed NDK ${version} (attempt ${attempt})."
    exit 0
  fi
  echo "NDK download or checksum failed (attempt ${attempt} of 3)." >&2
  sleep $((attempt * 10))
done

echo "Could not fetch NDK ${version} after 3 attempts." >&2
exit 1
