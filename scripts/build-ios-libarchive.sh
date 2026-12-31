#!/usr/bin/env bash
# Builds the static libraries behind the iPhone archive reader (rar, 7z, tar and compressed tars):
# libarchive with liblzma (7z, xz) and libzstd, for the device (arm64) and the simulator (arm64).
# Needs only Xcode's clang and make; sources come from the pinned release tarballs below and are
# checked against their SHA-256. Output: build/libarchive/ios/<slice>/{include,lib}. Nothing is committed.
# Called by scripts/prepare-ios-dependencies.sh. zlib, bzip2 and iconv come from the iOS SDK.
set -euo pipefail

repository_root="$(cd "$(dirname "$0")/.." && pwd -P)"
output_root="${repository_root}/build/libarchive/ios"

libarchive_version=3.8.12
libarchive_sha256=6f7a14d9988277aa115ef9b6c83a4aaae8e0ff0aa5861ed1e743dbd81f4d7454
libarchive_url="https://github.com/libarchive/libarchive/releases/download/v${libarchive_version}/libarchive-${libarchive_version}.tar.gz"
xz_version=5.8.5
xz_sha256=7393bd41ebac79c9817547f27b599a55db5574978f5902453f5a9e6665fec789
xz_url="https://github.com/tukaani-project/xz/releases/download/v${xz_version}/xz-${xz_version}.tar.gz"
zstd_version=1.5.7
zstd_sha256=eb33e51f49a15e023950cd7825ca74a4a2b43db8354825ac24fc1b7ee09e6fa3
zstd_url="https://github.com/facebook/zstd/releases/download/v${zstd_version}/zstd-${zstd_version}.tar.gz"
min_ios=16.1
stamp="libarchive-${libarchive_version}+xz-${xz_version}+zstd-${zstd_version}+ios${min_ios}"

work="$(mktemp -d "${TMPDIR:-/tmp}/nuvio-libarchive.XXXXXX")"
trap 'rm -rf "${work}"' EXIT

fetch() { # url sha256 file
    curl --fail --location --retry 5 --retry-all-errors --silent --show-error --output "${work}/$3" "$1"
    if [[ "$(shasum -a 256 "${work}/$3" | awk '{print $1}')" != "$2" ]]; then
        echo "Checksum mismatch for $3." >&2
        exit 1
    fi
}

# Prints what a failed configure says: the last lines, then the first compiler errors of config.log.
show_configure_failure() { # directory log
    tail -30 "$2" >&2
    if [[ -f "$1/config.log" ]]; then
        echo "---- config.log: first compiler errors in conftest" >&2
        grep -n -m8 -B4 -A4 "fatal error\|conftest.c:[0-9]*:[0-9]*: error" "$1/config.log" >&2 || true
        echo "---- config.log: header and type checks" >&2
        grep -n -m1 -A40 "checking for stdio.h" "$1/config.log" | cut -c1-400 >&2 || true
        grep -n -m1 -A30 "checking for mode_t" "$1/config.log" | cut -c1-400 >&2 || true
    fi
}

slice_is_built() { # slice
    [[ -f "${output_root}/$1/lib/libarchive.a" && "$(cat "${output_root}/$1/stamp" 2>/dev/null || true)" == "${stamp}" ]]
}

build_slice() { # slice sdk target-flags
    local slice="$1" sdk="$2" target_flags="$3"
    local prefix="${output_root}/${slice}"
    rm -rf "${prefix}"
    mkdir -p "${prefix}"

    local sysroot cc flags jobs
    sysroot="$(xcrun --sdk "${sdk}" --show-sdk-path)"
    cc="$(xcrun --sdk "${sdk}" --find clang)"
    flags="-arch arm64 -isysroot ${sysroot} ${target_flags} -O2 -fPIC -g0"
    jobs="$(sysctl -n hw.ncpu)"

    local src="${work}/${slice}"
    mkdir -p "${src}"
    tar -xzf "${work}/libarchive.tar.gz" -C "${src}"
    tar -xzf "${work}/xz.tar.gz" -C "${src}"
    tar -xzf "${work}/zstd.tar.gz" -C "${src}"

    echo "libarchive: building xz ${xz_version} (${slice})"
    (
        cd "${src}/xz-${xz_version}"
        ./configure --host=aarch64-apple-darwin --prefix="${prefix}" --disable-shared --enable-static \
            --disable-xz --disable-xzdec --disable-lzmadec --disable-lzmainfo --disable-lzma-links \
            --disable-scripts --disable-doc --disable-nls \
            CC="${cc}" CFLAGS="${flags}" > "${src}/xz-configure.log" 2>&1 || { show_configure_failure "${src}/xz-${xz_version}" "${src}/xz-configure.log"; exit 1; }
        make -j"${jobs}" install > "${src}/xz-make.log" 2>&1 || { tail -40 "${src}/xz-make.log" >&2; exit 1; }
    )

    echo "libarchive: building zstd ${zstd_version} (${slice})"
    (
        cd "${src}/zstd-${zstd_version}"
        make -C lib -j"${jobs}" install-static install-includes install-pc PREFIX="${prefix}" \
            CC="${cc}" CFLAGS="${flags}" > "${src}/zstd-make.log" 2>&1 || { tail -40 "${src}/zstd-make.log" >&2; exit 1; }
    )

    echo "libarchive: building libarchive ${libarchive_version} (${slice})"
    (
        cd "${src}/libarchive-${libarchive_version}"
        # la_cv_type_uid_t (libarchive's own cache name): the iOS 27.1 SDK declares uid_t in sys/_types, which configure's header grep misses; it then
        # writes `#define uid_t int` and every later check fails (CI 52066884710, config.log: _uid_t.h:31 cannot combine).
        # Only our own libraries are visible to pkg-config, never the host's.
        export PKG_CONFIG_LIBDIR="${prefix}/lib/pkgconfig" PKG_CONFIG_PATH=
        ./configure --host=aarch64-apple-darwin --prefix="${prefix}" --disable-shared --enable-static \
            --disable-bsdtar --disable-bsdcat --disable-bsdcpio --disable-bsdunzip --disable-acl --disable-xattr \
            --without-xml2 --without-expat --without-openssl --without-nettle --without-mbedtls --without-lz4 \
            --without-libb2 --with-zlib --with-bz2lib --with-lzma --with-zstd \
            la_cv_type_uid_t=yes \
            CC="${cc}" CFLAGS="${flags}" CPPFLAGS="-I${prefix}/include" LDFLAGS="-L${prefix}/lib" \
            > "${src}/libarchive-configure.log" 2>&1 || { show_configure_failure "${src}/libarchive-${libarchive_version}" "${src}/libarchive-configure.log"; exit 1; }
        # A silently missing codec would only show as "unsupported" on a user's device.
        for macro in HAVE_ZLIB_H HAVE_BZLIB_H HAVE_LZMA_H HAVE_ZSTD_H; do
            grep -q "#define ${macro} 1" config.h || { echo "libarchive: ${macro} missing from config.h (${slice})" >&2; exit 1; }
        done
        make -j"${jobs}" install-libLTLIBRARIES install-includeHEADERS install-pkgconfigDATA \
            > "${src}/libarchive-make.log" 2>&1 || { tail -40 "${src}/libarchive-make.log" >&2; exit 1; }
    )

    for header in archive.h archive_entry.h; do
        [[ -f "${prefix}/include/${header}" ]] || { echo "libarchive: ${header} was not installed (${slice})" >&2; exit 1; }
    done
    for library in libarchive.a liblzma.a libzstd.a; do
        [[ -f "${prefix}/lib/${library}" ]] || { echo "libarchive: ${library} was not built (${slice})" >&2; exit 1; }
    done
    # Encrypted zip (ZipCrypto, WinZip AES), rar5 and 7z need CommonCrypto; fail the build if the library lost it.
    # nm goes to a file first: `nm -u lib | grep -q` ends the pipe at the first match, nm dies of SIGPIPE, and pipefail then
    # reports the check as failed even though the symbol is there (CI run 52956984513: the symbol was linked, the warning came anyway).
    nm -A "${prefix}/lib/libarchive.a" > "${src}/libarchive-symbols.txt" 2>&1
    for symbol in _CCKeyDerivationPBKDF _CCHmacInit _CCCryptorCreateWithMode; do
        grep -q -E " U ${symbol}\$" "${src}/libarchive-symbols.txt" || {
            echo "libarchive (${slice}) does not reference ${symbol}: encrypted archives would not open." >&2
            exit 1
        }
    done
    echo "${stamp}" > "${prefix}/stamp"
}

# CI only (ios-libarchive.yml): a macOS slice made with the same flags, so a test binary can open real archives.
with_macos=0
[[ "${NUVIO_LIBARCHIVE_MACOS:-}" == "1" ]] && with_macos=1

if slice_is_built arm64 && slice_is_built arm64-simulator && { [[ "${with_macos}" == 0 ]] || slice_is_built macos; }; then
    exit 0
fi

fetch "${libarchive_url}" "${libarchive_sha256}" libarchive.tar.gz
fetch "${xz_url}" "${xz_sha256}" xz.tar.gz
fetch "${zstd_url}" "${zstd_sha256}" zstd.tar.gz

slice_is_built arm64 || build_slice arm64 iphoneos "-miphoneos-version-min=${min_ios}"
slice_is_built arm64-simulator || build_slice arm64-simulator iphonesimulator "-mios-simulator-version-min=${min_ios}"
if [[ "${with_macos}" == 1 ]]; then
    slice_is_built macos || build_slice macos macosx "-mmacosx-version-min=13.0"
fi
