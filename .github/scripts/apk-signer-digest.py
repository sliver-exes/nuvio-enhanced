"""Print the SHA-256 of the first signer certificate of an APK (v2/v3 signing block).

Reads the APK directly, so it does not depend on the text format of apksigner.
Usage: apk-signer-digest.py <apk>
"""
import hashlib
import struct
import sys

SIGNATURE_SCHEMES = (0x7109871A, 0xF05368C0)  # v2, v3


def u32(buf, off):
    return struct.unpack_from("<I", buf, off)[0]


def signer_digest(path):
    with open(path, "rb") as f:
        data = f.read()
    eocd = data.rfind(b"PK\x05\x06")
    if eocd < 0:
        raise ValueError("no end-of-central-directory record")
    cd_start = u32(data, eocd + 16)
    if data[cd_start - 16:cd_start] != b"APK Sig Block 42":
        raise ValueError("no APK signing block")
    size = struct.unpack_from("<Q", data, cd_start - 24)[0]
    block = data[cd_start - size:cd_start - 24]
    pos = 0
    while pos < len(block):
        length = struct.unpack_from("<Q", block, pos)[0]
        pair_id = u32(block, pos + 8)
        value = block[pos + 12:pos + 8 + length]
        pos += 8 + length
        if pair_id not in SIGNATURE_SCHEMES:
            continue
        signers = value[4:4 + u32(value, 0)]
        signer = signers[4:4 + u32(signers, 0)]
        signed_data = signer[4:4 + u32(signer, 0)]
        off = 4 + u32(signed_data, 0)  # skip the digests
        off += 4  # certificates sequence length
        cert = signed_data[off + 4:off + 4 + u32(signed_data, off)]
        return hashlib.sha256(cert).hexdigest()
    raise ValueError("no v2/v3 signature found")


if __name__ == "__main__":
    try:
        print(signer_digest(sys.argv[1]))
    except (OSError, ValueError, struct.error, IndexError) as err:
        print(f"apk-signer-digest: {sys.argv[1]}: {err}", file=sys.stderr)
        sys.exit(1)
