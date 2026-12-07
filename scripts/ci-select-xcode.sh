#!/usr/bin/env bash
# Pick the Xcode for iOS CI builds: 27.1 when the runner image has it, otherwise the image default.
# Exports DEVELOPER_DIR for the following steps and prints what was chosen.
set -euo pipefail
if [[ -d /Applications/Xcode_27.1.app ]]; then
  developer_dir=/Applications/Xcode_27.1.app/Contents/Developer
else
  developer_dir="$(xcode-select -p)"
fi
echo "DEVELOPER_DIR=${developer_dir}" >> "${GITHUB_ENV}"
echo "Using ${developer_dir}"
DEVELOPER_DIR="${developer_dir}" xcodebuild -version
