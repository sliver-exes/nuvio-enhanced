#!/usr/bin/env bash
# Prints a hash of everything the Release iosArm64 Kotlin framework is built from. The prebuild
# workflow names its artifact ios-relfw-<hash>; the release job looks it up with the same hash.
#
# Hashed: composeApp sources (minus tests and the Android-only source sets), the Gradle files,
# libs.versions.toml, nativeInterop (inside composeApp), prepare-ios-dependencies.sh, the decoded
# runtime local.properties, and a toolchain string (runner label, Xcode, disabled phases).
# Left out on purpose: Version.xcconfig (iOS reads its version from the bundle), docs/, .github/.
#
# Usage: ios-framework-fingerprint.sh <toolchain string>   (run after ci-ios-configure.sh)
set -euo pipefail
cd "$(dirname "$0")/.."
toolchain="${1:?toolchain string}"

sha() { if command -v sha256sum >/dev/null; then sha256sum; else shasum -a 256; fi; }

{
  git ls-files -s -- composeApp gradle build.gradle.kts settings.gradle.kts gradle.properties \
      gradlew scripts/prepare-ios-dependencies.sh \
    | awk '{ path = $4; for (i = 5; i <= NF; i++) path = path " " $i; print $2 "  " path }' \
    | grep -Ev '^[0-9a-f]+  composeApp/src/(android[A-Za-z]*|desktop[A-Za-z]*|[A-Za-z]*Test)/' \
    | LC_ALL=C sort -k2
  echo "local.properties  $(sha < local.properties | cut -d' ' -f1)"
  echo "toolchain  ${toolchain}"
} | sha | cut -c1-16
