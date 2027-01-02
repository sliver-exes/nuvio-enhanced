#!/usr/bin/env bash
# One shard of the simulations (sim.yml): Nuvio's real rclone, download/archive, and Trakt/addon/search/web-resolver code
# against real or local test servers. Usage: ci-sim.sh <shard>   (a shard name from sim-shards.txt, or "all")
# sim-shards.txt lists the test classes of every shard; a shard builds only the fixtures its classes need:
#   1. rclone 1.76.0 (checksum verified), the fixture remotes and an rcd on localhost with --tpslimit 12
#   2. zip and p7zip, the archive fixtures (ci-dl-sim-fixtures.sh)
#   3. ffmpeg samples with their ffprobe JSON (the media info sim, issue 450)
#   4. one Gradle run of the host tests of the shard's classes
#   5. a per-test result list (name and pass, skip or fail) from the JUnit XML, in the log and the job summary,
#      the time per class, and build/sim-ids/<shard>.txt for the total check (sim-total.py)
# Every rclone call carries --tpslimit 12. Needs LOCAL_PROPERTIES_BASE64. Every exit code is checked.
set -euo pipefail
cd "$(dirname "$0")/../.."
root="$(pwd)"
export LC_ALL=C.UTF-8
export NUVIO_SIM_SVC=1

shard="${1:?usage: ci-sim.sh <shard|all>}"
pkg=com.nuvio.app.features
if [[ "${shard}" == all ]]; then
  mapfile -t classes < <(awk '!/^#/ && NF {print $2}' "${root}/.github/scripts/sim-shards.txt")
else
  mapfile -t classes < <(awk -v s="${shard}" '$1 == s {print $2}' "${root}/.github/scripts/sim-shards.txt")
fi
if (( ${#classes[@]} == 0 )); then
  echo "::error::shard ${shard} has no class in .github/scripts/sim-shards.txt"
  exit 1
fi
needs() {
  local c
  for c in "${classes[@]}"; do
    [[ "${c}" == "$1"* ]] && return 0
  done
  return 1
}
echo "shard ${shard}: ${#classes[@]} classes"
printf '  %s\n' "${classes[@]}"

rwork="${RUNNER_TEMP:-$(mktemp -d)}/rclone-sim"
dwork="${RUNNER_TEMP:-$(mktemp -d)}/dl-sim"
pwork="${RUNNER_TEMP:-$(mktemp -d)}/pinfo-sim"
svc_report=composeApp/build/sim-svc/report.txt
rcd_pid=""
s3_pid=""
trap 'kill ${rcd_pid} ${s3_pid} 2>/dev/null || true' EXIT

# ---- 1. rclone -------------------------------------------------------------------------------------------------------
if needs rclone.sim.; then
version=1.76.0
# SHA-256 of rclone-v1.76.0-linux-amd64.zip, from https://downloads.rclone.org/v1.76.0/SHA256SUMS
zip_sha256=b00f00b3266c3764413afe599d3ec316f6f43b3e0ea8a0bc1d186d2133e46df7
port=5572

rm -rf "${rwork}"
mkdir -p "${rwork}"
curl -sSfL --retry 3 -o "${rwork}/rclone.zip" "https://downloads.rclone.org/v${version}/rclone-v${version}-linux-amd64.zip"
echo "${zip_sha256}  ${rwork}/rclone.zip" | sha256sum -c -
unzip -q -o "${rwork}/rclone.zip" -d "${rwork}"
rclone="${rwork}/rclone-v${version}-linux-amd64/rclone"
"${rclone}" version --tpslimit 12

"${root}/scripts/rclone-sim/fixtures.sh" "${rwork}/fx" "${rclone}"

# A big remote behind a backend that has ListR (the index sim): `rclone serve s3` over 50,000 empty files in 5,050
# folders (50 top folders, 100 folders each, 10 files each). Its request log is how the sim counts list requests.
s3dir="${rwork}/s3"
python3 - "${s3dir}/bkt" <<'PY'
import os, sys
root = sys.argv[1]
for t in range(50):
    for s in range(100):
        d = os.path.join(root, "T%03d" % t, "S%04d" % s)
        os.makedirs(d)
        for f in range(10):
            name = ("Movie.%d.%d.%d.mkv" if f % 3 == 0 else "f%d%d%d.srt" if f % 3 == 1 else "x%d%d%d.txt") % (t, s, f)
            open(os.path.join(d, name), "w").close()
PY
cat >> "${rwork}/fx/rclone.conf" <<CONF

[sim-s3raw]
type = s3
provider = Other
access_key_id = SIMKEYID1
secret_access_key = simsecretkey1
endpoint = http://127.0.0.1:9001
force_path_style = true

[sim-s3big]
type = alias
remote = sim-s3raw:bkt
CONF
"${rclone}" serve s3 "${s3dir}" --addr 127.0.0.1:9001 --auth-key SIMKEYID1,simsecretkey1 -vv --log-file "${rwork}/s3.log" > /dev/null 2>&1 &
s3_pid=$!

"${rclone}" rcd --rc-addr "127.0.0.1:${port}" --rc-no-auth --tpslimit 12 --config "${rwork}/fx/rclone.conf" > "${rwork}/rcd.log" 2>&1 &
rcd_pid=$!

ready=0
for _ in $(seq 1 30); do
  if curl -sSf -X POST -H 'Content-Type: application/json' -d '{}' "http://127.0.0.1:${port}/core/version" > /dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
if [[ "${ready}" != 1 ]]; then
  echo "::error::rclone rcd did not come up"
  cat "${rwork}/rcd.log"
  exit 1
fi

mkdir -p build/rclone-sim
: > "${rwork}/report.txt"
{
  echo "url=http://127.0.0.1:${port}"
  echo "dir=${rwork}/fx"
  echo "report=${rwork}/report.txt"
  echo "bin=${rclone}"
  echo "s3log=${rwork}/s3.log"
} > build/rclone-sim/env.properties
fi


# ---- 2. downloads and archives ---------------------------------------------------------------------------------------
if needs sim.dl.; then
rm -rf "${dwork}"
mkdir -p "${dwork}"

if ! command -v zip > /dev/null || ! { command -v 7z > /dev/null || command -v 7za > /dev/null || command -v 7zz > /dev/null; }; then
  for attempt in 1 2 3; do
    sudo apt-get update -qq && sudo apt-get install -y -qq zip p7zip-full && break
    echo "apt attempt ${attempt} failed"
    sleep 5
  done
fi
"${root}/.github/scripts/ci-dl-sim-fixtures.sh" "${dwork}/fx"

mkdir -p build/dl-sim
: > "${dwork}/report.txt"
: > "${dwork}/numbers.txt"
{
  echo "dir=${dwork}/fx"
  echo "report=${dwork}/report.txt"
  echo "numbers=${dwork}/numbers.txt"
} > build/dl-sim/env.properties
fi


# ---- 2b. media info samples (issue 450) ------------------------------------------------------------------------------
# Two real files made by ffmpeg, and what ffprobe says about each; the pinfo sim compares the info sheet's rows to it.
if needs sim.pinfo.; then
rm -rf "${pwork}"
mkdir -p "${pwork}"
if ! command -v ffmpeg > /dev/null || ! command -v ffprobe > /dev/null; then
  for attempt in 1 2 3; do
    sudo apt-get update -qq && sudo apt-get install -y -qq ffmpeg && break
    echo "apt attempt ${attempt} failed"
    sleep 5
  done
fi
ffmpeg -version | head -n 1
printf '1\n00:00:00,000 --> 00:00:02,000\nHello\n\n' > "${pwork}/sub.srt"
ffmpeg -nostdin -v error -y \
  -f lavfi -i testsrc2=size=1280x720:rate=24 -f lavfi -i sine=frequency=440:sample_rate=48000 -t 10 \
  -c:v libx264 -b:v 1500k -pix_fmt yuv420p -c:a aac -b:a 128k -ac 2 -movflags +faststart "${pwork}/sample.mp4"
ffmpeg -nostdin -v error -y \
  -f lavfi -i testsrc2=size=1920x800:rate=24 -f lavfi -i sine=frequency=440:sample_rate=48000 \
  -f lavfi -i sine=frequency=880:sample_rate=48000 -i "${pwork}/sub.srt" -t 10 \
  -map 0:v -map 1:a -map 2:a -map 3:s \
  -c:v libx264 -b:v 2500k -pix_fmt yuv420p -c:a:0 aac -b:a:0 128k -ac:a:0 2 -c:a:1 ac3 -b:a:1 384k -ac:a:1 6 -c:s srt \
  -metadata:s:a:0 language=eng -metadata:s:a:1 language=fra -metadata:s:s:0 language=eng "${pwork}/sample.mkv"
for f in sample.mp4 sample.mkv; do
  ffprobe -v error -show_format -show_streams -of json "${pwork}/${f}" > "${pwork}/${f}.ffprobe.json"
  ls -l "${pwork}/${f}"
done
mkdir -p build/pinfo-sim
echo "dir=${pwork}" > build/pinfo-sim/env.properties
fi


# ---- 3. services -----------------------------------------------------------------------------------------------------
rm -rf composeApp/build/sim-svc
mkdir -p composeApp/build/sim-svc
: > "${svc_report}"

mkdir -p ~/.gradle
{
  echo 'org.gradle.caching=true'
  echo 'org.gradle.configuration-cache=true'
  echo 'org.gradle.configuration-cache.problems=warn'
  echo 'systemProp.org.gradle.internal.repository.max.tentatives=6'
  echo 'systemProp.org.gradle.internal.repository.initial.backoff=1000'
  echo 'systemProp.org.gradle.internal.http.connectionTimeout=60000'
  echo 'systemProp.org.gradle.internal.http.socketTimeout=120000'
} >> ~/.gradle/gradle.properties

printf '%s' "${LOCAL_PROPERTIES_BASE64:?LOCAL_PROPERTIES_BASE64 is not set}" | base64 --decode > local.properties
sed -i -E '/^[[:space:]]*(sdk\.dir|NUVIO_RELEASE_STORE_FILE)[[:space:]]*=/d' local.properties

if ! grep -Eq '^[[:space:]]*TRAKT_CLIENT_ID[[:space:]]*=[[:space:]]*[^[:space:]]' local.properties; then
  printf '\nTRAKT_CLIENT_ID=sim-client-id\n' >> local.properties
fi

jvmargs="-Xmx${SIM_GRADLE_XMX:-5g} -Xms512m -Dfile.encoding=UTF-8 -XX:MaxMetaspaceSize=1g -XX:+UseParallelGC"

# -Pkotlin.incremental=false: the restored build state can break the incremental compile (run 52124849677: "Incremental
# compilation failed: The following FqNames can't be derived from DirtyData"); this job compiles from the task inputs.
# --rerun: never an up-to-date or cached "pass" from an earlier run; the tests read servers and fixtures that are not Gradle inputs.
rm -rf composeApp/build/test-results
filters=()
groups=()
for c in "${classes[@]}"; do
  filters+=(--tests "${pkg}.${c}")
  groups+=("${c##*.}=${pkg}.${c}")
done
gradle_status=0
.github/scripts/retry-on-network.sh ./gradlew :composeApp:testAndroidHostTest --rerun \
  "${filters[@]}" \
  --parallel \
  -Pnuvio.android.distribution=full \
  -Pnuvio.abis=arm64-v8a \
  -Dorg.gradle.jvmargs="${jvmargs}" \
  -Pkotlin.compiler.execution.strategy=in-process \
  -Pkotlin.incremental=false \
  --stacktrace || gradle_status=$?

# ---- 4. report -------------------------------------------------------------------------------------------------------
mkdir -p build/sim-ids
SIM_IDS_OUT="build/sim-ids/${shard}.txt" python3 .github/scripts/sim-report.py composeApp/build/test-results "${groups[@]}" \
  || report_status=$?
for f in "${rwork}/report.txt" "${dwork}/report.txt" "${svc_report}"; do
  [[ -s "${f}" ]] || continue
  echo "::group::KnownBug lines ${f}"
  cat "${f}"
  echo "::endgroup::"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    { echo '### known bugs that still reproduce'; echo '```'; cat "${f}"; echo '```'; } >> "${GITHUB_STEP_SUMMARY}"
  fi
done
if [[ -s "${dwork}/numbers.txt" ]]; then
  echo "::group::measured numbers (downloads)"
  cat "${dwork}/numbers.txt"
  echo "::endgroup::"
  if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
    { echo '### measured numbers (downloads)'; echo '```'; cat "${dwork}/numbers.txt"; echo '```'; } >> "${GITHUB_STEP_SUMMARY}"
  fi
fi
if (( gradle_status != 0 )); then
  echo "::error::the simulation tests failed (status ${gradle_status}); rcd log tail follows."
  [[ -f "${rwork}/rcd.log" ]] && tail -n 40 "${rwork}/rcd.log"
  exit 1
fi
exit "${report_status:-0}"
