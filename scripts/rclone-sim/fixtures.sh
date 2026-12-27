#!/usr/bin/env bash
# Builds the fixture remotes of the rclone simulation: local directories and an rclone.conf that points at them.
#   usage: fixtures.sh <output dir> <rclone binary>
# The directories are the oracle of the tests: they count what is on disk, not what rclone says. The layout here is
# the contract with composeApp/src/androidHostTest/kotlin/com/nuvio/app/features/rclone/sim/SimSupport.kt.
# Videos are one byte (the app indexes names and sizes only). Every rclone call carries --tpslimit 12.
set -euo pipefail

out="${1:?usage: fixtures.sh <output dir> <rclone binary>}"
rclone="${2:?usage: fixtures.sh <output dir> <rclone binary>}"
rm -rf "${out}"
mkdir -p "${out}/data"
data="$(cd "${out}/data" && pwd)"

video() { mkdir -p "$(dirname "$1")"; printf 'x' > "$1"; }

# ---- plain: movies, series (one with a Series type hint to honour), a root file, a duplicate, a name with spaces ----
p="${data}/plain"
video "${p}/root.mkv"
video "${p}/Movies/Alpha (2001)/Alpha.2001.1080p.mkv"
printf 'sub' > "${p}/Movies/Alpha (2001)/Alpha.2001.1080p.srt"
video "${p}/Movies/Alpha (2001)/Copy/Alpha.2001.1080p.mkv"
video "${p}/Movies/Beta (2002)/Beta.2002.720p.mp4"
video "${p}/Series/Gamma/Season 1/Gamma.S01E01.1080p.mkv"
video "${p}/Series/Gamma/Season 1/Gamma.S01E02.1080p.mkv"
video "${p}/Series/Gamma/Season 2/Gamma.S02E01.1080p.mkv"
video "${p}/Series/Hinted/Season 2/05 Pilot.mkv"
video "${p}/Series/Hinted/Season 2/06 Second.mkv"
video "${p}/with space/My Movie 2011 1080p.mkv"

# ---- one remote per odd shape ----------------------------------------------------------------------------------
mkdir -p "${data}/empty"
for n in pack.zip pack.rar pack.7z pack.7z.001 pack.part2.rar; do
  mkdir -p "${data}/archives"
  printf 'a' > "${data}/archives/${n}"
done
deep="${data}/deep"
for i in 1 2 3 4 5 6 7 8 9 10; do deep="${deep}/l${i}"; done
video "${deep}/deep.mkv"
video "${data}/unicode/Ünï cödé 映画 (2010)/Ünï cödé 2010.mkv"
video "${data}/unicode/with space/My Movie 2011 1080p.mkv"
# About 5000 small files: 50 folders of 100 videos.
for d in {00..49}; do
  mkdir -p "${data}/many/d${d}"
  for f in {001..100}; do printf 'x' > "${data}/many/d${d}/v${d}-${f}.mkv"; done
done
# A folder the tests change (add, change, remove) and put back; "later" is empty when the index runs.
mkdir -p "${data}/mut/dir" "${data}/mut/later"
printf 'x' > "${data}/mut/a.mkv"
printf 'x' > "${data}/mut/dir/b.mkv"
printf 'x' > "${data}/mut/dir/c.mkv"

# ---- combine upstreams (hidden and switched OFF in the app; the combine must index through them anyway) ----------
# up1 holds a folder named like its mount point: the combine shows pb-drop/pb-drop (the lone same-named child).
video "${data}/up1/pb-drop/Delta (2020)/Delta.2020.1080p.mkv"
video "${data}/up1/pb-drop/Delta (2020)/Extras/Delta.Making.Of.mkv"
video "${data}/up2/Epsilon (2015)/Epsilon.2015.720p.mkv"
video "${data}/up2/Nested/One/Two/Zeta.2016.mkv"
video "${data}/up3/Eta/Season 1/Eta.S01E01.mkv"
video "${data}/up3/Eta/Season 1/Eta.S01E02.mkv"

# ---- crypt over local: the plain copy is the oracle, the encrypted copy is what rclone reads ----------------------
c="${data}/crypt-plain"
video "${c}/Theta (2018)/Theta.2018.1080p.mkv"
printf 'sub' > "${c}/Theta (2018)/Theta.2018.srt"
video "${c}/Iota/Season 1/Iota.S01E01.mkv"
video "${c}/Root crypt.mkv"
mkdir -p "${data}/crypt-store"

pw="$("${rclone}" obscure "sim-password" --tpslimit 12)"
salt="$("${rclone}" obscure "sim-salt-password" --tpslimit 12)"
conf="${out}/rclone.conf"
# Local directories are reached through alias remotes so that the remote's root is the fixture folder, as it is for a
# cloud remote ("sim-up1:" and the like are plain local remotes, used by the combine with an absolute path).
cat > "${conf}" <<CONF
[sim-plain]
type = alias
remote = ${p}

[sim-alias]
type = alias
remote = sim-plain:Movies

[sim-empty]
type = alias
remote = ${data}/empty

[sim-archives]
type = alias
remote = ${data}/archives

[sim-deep]
type = alias
remote = ${data}/deep

[sim-unicode]
type = alias
remote = ${data}/unicode

[sim-many]
type = alias
remote = ${data}/many

[sim-mut]
type = alias
remote = ${data}/mut

[sim-up1]
type = local

[sim-up2]
type = local

[sim-up3]
type = local

[sim-combine]
type = combine
upstreams = pb-drop=sim-up1:${data}/up1 Movies=sim-up2:${data}/up2 Series=sim-up3:${data}/up3

[sim-crypt-raw]
type = local

[sim-crypt]
type = crypt
remote = sim-crypt-raw:${data}/crypt-store
password = ${pw}
password2 = ${salt}
CONF

"${rclone}" --config "${conf}" copy "${c}" "sim-crypt:" --tpslimit 12
echo "fixtures ready in ${out}"
