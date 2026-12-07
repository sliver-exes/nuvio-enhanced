#!/usr/bin/env bash
# Fail-fast check for the iOS build: type-check the app's Swift sources against the SDK of the selected Xcode,
# without the Kotlin/Native link. The ComposeApp framework is replaced by ci/swift-stubs/ComposeApp.swift.
# Usage: scripts/ci-swift-preflight.sh [repo-root-with-the-sources]   (default: this repository)
# Left out: the three player files that import libmpv/FFmpeg (their binary frameworks are not fetched here);
# ci/swift-stubs/PlayerStubs.swift stands in for the few types the other files use from them.
set -euo pipefail

tool_root="$(cd "$(dirname "$0")/.." && pwd -P)"
source_root="$(cd "${1:-${tool_root}}" && pwd -P)"
stubs="${tool_root}/ci/swift-stubs"
work="$(mktemp -d "${TMPDIR:-/tmp}/swift-preflight.XXXXXX")"
trap 'rm -rf "${work}"' EXIT

xcodebuild -version
sdk="$(xcrun --sdk iphoneos --show-sdk-path)"
echo "iOS SDK: $(xcrun --sdk iphoneos --show-sdk-version) (${sdk})"
xcrun swiftc --version
target="arm64-apple-ios16.1"
flags=(-sdk "${sdk}" -target "${target}" -swift-version 5)

start=$SECONDS
xcrun swiftc -emit-module -parse-as-library -module-name ComposeApp "${flags[@]}" \
  "${stubs}/ComposeApp.swift" -emit-module-path "${work}/ComposeApp.swiftmodule"

sources=()
while IFS= read -r file; do sources+=("${file}"); done < <(
  find "${source_root}/iosApp/iosApp" -name '*.swift' \
    ! -name MPVPlayerBridge.swift ! -name AudioSyncNativeBridge.swift ! -name FFmpegSeekPreviewGenerator.swift | sort)
echo "Type-checking ${#sources[@]} Swift files from ${source_root}/iosApp/iosApp"

# The full compiler output goes to the log; the exit code of swiftc decides.
status=0
xcrun swiftc -typecheck "${flags[@]}" -I "${work}" "${stubs}/PlayerStubs.swift" "${sources[@]}" > "${work}/out.txt" 2>&1 || status=$?
sed "s#${source_root}/##" "${work}/out.txt"
echo "swift-preflight: $([[ ${status} == 0 ]] && echo PASS || echo "FAIL (swiftc exit ${status})") in $((SECONDS - start)) s"
exit "${status}"
