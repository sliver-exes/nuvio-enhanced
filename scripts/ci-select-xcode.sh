#!/usr/bin/env bash
# Select Xcode 27.1 for iOS CI jobs: the xcode-27 runner image has it at /Applications/Xcode_27.1.app
# (upstream commits 1a083e4fa and 58160dc57 pin the same path). No fallback: a different Xcode would use a
# different SDK than the release is meant for, so a missing 27.1 fails here, before the long job.
# Exports DEVELOPER_DIR for the following steps and prints what was chosen.
set -euo pipefail
developer_dir="/Applications/Xcode_27.1.app/Contents/Developer"
if [[ ! -d "${developer_dir}" ]]; then
  shopt -s nullglob
  installed=(/Applications/Xcode*.app)
  echo "::error::${developer_dir} not found on this runner. Installed: ${installed[*]}"
  exit 1
fi
echo "DEVELOPER_DIR=${developer_dir}" >> "${GITHUB_ENV}"
echo "Using ${developer_dir}"
DEVELOPER_DIR="${developer_dir}" xcodebuild -version
