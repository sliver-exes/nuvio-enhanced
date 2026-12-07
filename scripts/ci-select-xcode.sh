#!/usr/bin/env bash
# Pick the Xcode for iOS CI jobs: 26.6 (what releases shipped with), else 27.1, else the image default.
# Exports DEVELOPER_DIR for the following steps and prints what was chosen.
set -euo pipefail
developer_dir=""
for candidate in /Applications/Xcode_26.6.app /Applications/Xcode_27.1.app; do
  if [[ -d "${candidate}" ]]; then developer_dir="${candidate}/Contents/Developer"; break; fi
done
[[ -n "${developer_dir}" ]] || developer_dir="$(xcode-select -p)"
echo "DEVELOPER_DIR=${developer_dir}" >> "${GITHUB_ENV}"
echo "Using ${developer_dir}"
DEVELOPER_DIR="${developer_dir}" xcodebuild -version
