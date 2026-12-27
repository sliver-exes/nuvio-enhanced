#!/usr/bin/env bash
# Builds the archive and payload fixtures of the downloads simulation (dl-sim.yml), in CI, never in git.
#   usage: ci-dl-sim-fixtures.sh <output dir>
# The real tools make the archives: Info-ZIP zip, p7zip 7z, tar, gzip, split. Python writes only what no tool writes:
# the stored-block deflate layout of the Hope file (uniform blocks, see ZipEntryLayout.kt detectStoredBlocks), a zip64
# archive, and the season-pack subtitle files in three encodings. RAR cannot be created freely, so the two RAR sets are
# the stored (method 0) fixtures of libarchive's own test suite, fetched from a pinned commit (BSD-2-Clause, see
# https://github.com/libarchive/libarchive/blob/master/COPYING):
#   libarchive/test/test_read_format_rar5_stored.rar.uu                       RAR5 store, one file helloworld.txt
#   libarchive/test/test_rar_multivolume_uncompressed_files.part01..10.rar.uu RAR4 store, 10 volumes
# The videos are not real: the first bytes are the Matroska magic, the rest is seeded, partly compressible data. The
# files on disk are the oracle of the tests (they read them back), nothing is hard-coded.
set -euo pipefail

out="${1:?usage: ci-dl-sim-fixtures.sh <output dir>}"
rm -rf "${out}"
mkdir -p "${out}/split" "${out}/rar" "${out}/pack"
out="$(cd "${out}" && pwd)"

# A pinned libarchive commit: the fixtures never change under the simulation.
libarchive_ref="${LIBARCHIVE_REF:-v3.7.7}"

python3 - "${out}" "${libarchive_ref}" <<'PY'
import binascii, os, random, struct, sys, time, urllib.request, zlib

out, ref = sys.argv[1], sys.argv[2]

def payload(size, seed):
    r = random.Random(seed)
    parts = [bytes([0x1A, 0x45, 0xDF, 0xA3])]
    total = 4
    while total < size:
        # 16 KiB of noise, then 48 KiB of a repeating pattern: about three quarters compress away.
        noise = r.randbytes(16 * 1024)
        pattern = (bytes(range(251)) * 200)[: 48 * 1024]
        parts += [noise, pattern]
        total += len(noise) + len(pattern)
    return b"".join(parts)[:size]

def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)

video = payload(6 * 1024 * 1024, 42)
write(f"{out}/video.mkv", video)
write(f"{out}/big.mkv", payload(12 * 1024 * 1024, 43))

def stored_block_deflate(data, block):
    chunks = [data[i:i + block] for i in range(0, len(data), block)]
    res = bytearray()
    for i, c in enumerate(chunks):
        res += bytes([1 if i == len(chunks) - 1 else 0]) + struct.pack("<HH", len(c), len(c) ^ 0xFFFF) + c
    return bytes(res)

def zip_entry_bytes(name, method, comp, crc, usize, flags=0):
    n = name.encode()
    local = struct.pack("<IHHHHHIIIHH", 0x04034B50, 20, flags, method, 0, 0x21, crc, len(comp), usize, len(n), 0) + n + comp
    return local

def write_zip(path, entries):
    # entries: (name, method, compressed bytes, crc32, uncompressed size)
    body = bytearray()
    central = bytearray()
    for name, method, comp, crc, usize in entries:
        offset = len(body)
        body += zip_entry_bytes(name, method, comp, crc, usize)
        n = name.encode()
        central += struct.pack("<IHHHHHHIIIHHHHHII", 0x02014B50, 20, 20, 0, method, 0, 0x21, crc, len(comp), usize, len(n), 0, 0, 0, 0, 0, offset) + n
    cd_offset = len(body)
    body += central
    body += struct.pack("<IHHHHIIH", 0x06054B50, 0, 0, len(entries), len(entries), len(central), cd_offset, 0)
    write(path, bytes(body))

crc = zlib.crc32(video) & 0xFFFFFFFF
# The Hope layout: a method 8 entry that is only stored blocks of one size, so a byte offset maps to a block offset.
write_zip(f"{out}/blocks.zip", [("video.mkv", 8, stored_block_deflate(video, 32768), crc, len(video))])

import zipfile
with zipfile.ZipFile(f"{out}/zip64.zip", "w", zipfile.ZIP_STORED) as z:
    with z.open("video.mkv", "w", force_zip64=True) as f:
        f.write(video)

# Season pack: three episodes, three subtitle encodings, junk.
def sub(text, enc):
    return text.encode(enc)
srt = "1\n00:00:01,000 --> 00:00:03,000\nCafé crème, déjà vu à l'été.\n\n2\n00:00:04,000 --> 00:00:06,000\nÀ très bientôt, mon élève préféré.\n"
pack = f"{out}/pack"
for n in (1, 2, 3):
    write(f"{pack}/Show.S01E0{n}.720p.mkv", payload(300 * 1024, 100 + n))
write(f"{pack}/Show.S01E01.720p.srt", sub(srt, "utf-8"))
write(f"{pack}/Show.S01E02.720p.srt", b"\xff\xfe" + srt.encode("utf-16-le"))
write(f"{pack}/Show.S01E03.720p.srt", sub(srt, "cp1252"))
write(f"{pack}/Sample/Show.S01E01.sample.mkv", payload(20 * 1024, 7))
write(f"{pack}/Show.nfo", b"release info\n")
write(f"{pack}/RARBG.txt", b"visit us\n")
write(f"{pack}/poster.jpg", b"\xff\xd8\xff\xe0" + bytes(200))
write(f"{pack}/__MACOSX/._Show.S01E01.720p.mkv", bytes(120))

# libarchive's stored RAR fixtures: uudecode with binascii (the uu module is gone in new Pythons).
def fetch_uu(name):
    url = f"https://raw.githubusercontent.com/libarchive/libarchive/{ref}/libarchive/test/{name}.uu"
    last = None
    for attempt in range(6):
        try:
            text = urllib.request.urlopen(url, timeout=60).read()
            break
        except Exception as e:  # network blip (run 52134061997: HTTP 503 "max_conn reached" on 3 instant tries): back off, retry, then fail loudly
            last = e
            time.sleep(5 * (attempt + 1))
    else:
        raise SystemExit(f"cannot fetch {url}: {last}")
    data = b""
    for line in text.split(b"\n")[1:]:
        if line.startswith(b"end"):
            break
        if line.strip():
            data += binascii.a2b_uu(line)
    return data

write(f"{out}/rar/stored5.rar", fetch_uu("test_read_format_rar5_stored.rar"))
for i in range(1, 11):
    n = f"test_rar_multivolume_uncompressed_files.part{i:02d}.rar"
    write(f"{out}/rar/multi.part{i:02d}.rar", fetch_uu(n))
PY

cd "${out}"
command -v zip > /dev/null
sevenz="$(command -v 7z || command -v 7za || command -v 7zz)"

zip -q -0 -j stored.zip video.mkv
zip -q -6 -j deflate.zip video.mkv
zip -q -6 -j big-deflate.zip big.mkv
zip -q -P secret -j password.zip video.mkv
( cd pack && zip -q -r ../pack.zip . )
tar -cf video.tar video.mkv
tar -czf video.tar.gz video.mkv
"${sevenz}" a -bso0 -bsp0 -m0=copy video-copy.7z video.mkv
"${sevenz}" a -bso0 -bsp0 -m0=lzma -mx=5 video-lzma.7z video.mkv
"${sevenz}" a -bso0 -bsp0 -v2m -m0=copy split/video.7z video.mkv
split -b 2M -d -a 3 --numeric-suffixes=1 video.mkv split/raw.mkv.

ls -l "${out}" "${out}/split" "${out}/rar" > "${out}/MANIFEST.txt"
echo "dl-sim fixtures in ${out}"
