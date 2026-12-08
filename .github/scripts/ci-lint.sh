#!/usr/bin/env bash
# actionlint (pinned, checksum-verified) on the workflows and shellcheck on the CI scripts.
# actionlint also runs shellcheck on every run: block. Runs next to Gradle in check.yml.
set -euo pipefail
cd "$(dirname "$0")/../.."

tmp="${RUNNER_TEMP:-$(mktemp -d)}"
curl -sSfL -o "${tmp}/actionlint.tgz" https://github.com/rhysd/actionlint/releases/download/v1.7.7/actionlint_1.7.7_linux_amd64.tar.gz
echo "023070a287cd8cccd71515fedc843f1985bf96c436b7effaecce67290e7e0757  ${tmp}/actionlint.tgz" | sha256sum -c -
tar -xzf "${tmp}/actionlint.tgz" -C "${tmp}" actionlint

"${tmp}/actionlint" ${ACTIONLINT_SHELLCHECK:+-shellcheck="${ACTIONLINT_SHELLCHECK}"}
shellcheck_bin="${ACTIONLINT_SHELLCHECK:-shellcheck}"
"${shellcheck_bin}" scripts/ci-*.sh scripts/build-ios-ipa.sh .github/scripts/*.sh
echo "actionlint and shellcheck passed."
