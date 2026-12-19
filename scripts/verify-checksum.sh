#!/usr/bin/env bash
# Checks files downloaded from a rixau/tak-ci-resources release against the
# SHA-256 pinned for them in scripts/ci-checksums.sha256 (#109), so a replaced
# or corrupted asset fails the build instead of being compiled against or
# installed.
#
# Usage: scripts/verify-checksum.sh <release-tag> <file>...
#
# Each file is looked up as "<release-tag>/<its basename>". A file with no pin
# fails too: an asset nobody has checked is not trusted. Every file is checked
# before exiting, and each mismatch is reported as a GitHub Actions ::error::
# naming the expected and the actual hash. Exit 0 if all match, else 1; 64 on
# bad usage.
set -uo pipefail

PINS="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/ci-checksums.sha256"

[ "$#" -ge 2 ] || { echo "usage: verify-checksum.sh <release-tag> <file>..." >&2; exit 64; }
TAG="$1"
shift

err() { echo "::error title=${1}::${2}" >&2; }

[ -f "${PINS}" ] || { err "No checksums" "${PINS} is missing"; exit 1; }

# sha256sum on Linux, shasum on a stock Mac. With neither, nothing can be
# checked: say so, rather than reporting every file as a mismatch.
if command -v sha256sum >/dev/null 2>&1; then
    sha256_of() { sha256sum "$1" | cut -d' ' -f1; }
elif command -v shasum >/dev/null 2>&1; then
    sha256_of() { shasum -a 256 "$1" | cut -d' ' -f1; }
else
    err "No SHA-256 tool found" "verify-checksum.sh needs sha256sum or shasum on PATH to check ${*}. Install one (coreutils or perl's shasum) and rerun; the files themselves were not checked."
    exit 1
fi

FAILS=0
for f in "$@"; do
    key="${TAG}/$(basename "${f}")"
    # Exact match on the second field; comments and blank lines never match.
    expected=$(awk -v k="${key}" '$1 !~ /^#/ && $2 == k { print $1; exit }' "${PINS}")
    if [ -z "${expected}" ]; then
        err "No pinned checksum" "${key} has no SHA-256 in scripts/ci-checksums.sha256. Download it, check it, and add its line."
        FAILS=$((FAILS + 1))
        continue
    fi
    if [ ! -f "${f}" ]; then
        err "Missing download" "${key}: ${f} does not exist"
        FAILS=$((FAILS + 1))
        continue
    fi
    actual=$(sha256_of "${f}")
    if [ -z "${actual}" ]; then
        err "Could not hash" "${key}: computing the SHA-256 of ${f} failed"
        FAILS=$((FAILS + 1))
        continue
    fi
    if [ "${actual}" != "${expected}" ]; then
        err "Checksum mismatch" "${key}: expected sha256 ${expected}, got ${actual} (${f}). The release asset changed or the download is corrupt. If it was replaced on purpose, update scripts/ci-checksums.sha256; otherwise delete the file and download it again."
        FAILS=$((FAILS + 1))
        continue
    fi
    echo "sha256 ok: ${key}"
done

[ "${FAILS}" = 0 ]
