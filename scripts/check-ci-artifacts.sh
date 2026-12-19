#!/usr/bin/env bash
# Run before uploading a CI artifact folder from this public repo (#109). Fails
# if the folder holds anything but the screenshots, UI dumps and logs the e2e
# job means to upload, so a private binary that lands there by mistake (the
# ATAK APK, an SDK jar, the signing keystore) is never published.
#
# Usage: scripts/check-ci-artifacts.sh <dir>
# Env:   CI_ARTIFACT_MAX_MB  largest file allowed, in MiB (default 64; a whole
#                            e2e run's logcat is about 8)
#
# A file fails if it:
#   - is not a regular file (a symlink could point at anything);
#   - has an extension other than .png .xml .txt .log .json;
#   - is bigger than the cap;
#   - starts like a ZIP (APK, JAR, AAR), a Java keystore, a DEX file, or a
#     gzip, xz, zstd, 7z or tar archive, whatever its name;
#   - has the name or the SHA-256 of an asset pinned in
#     scripts/ci-checksums.sha256 (the private release files).
# Only paths and reasons are printed, never contents: the output is a public log.
# A missing or empty folder passes (nothing to upload); a symlinked one fails. Exit 0 clean, 1 if
# anything failed, 64 on bad usage.
set -uo pipefail

[ "$#" = 1 ] || { echo "usage: check-ci-artifacts.sh <dir>" >&2; exit 64; }
DIR="$1"
MAX_MB="${CI_ARTIFACT_MAX_MB:-64}"
[[ "${MAX_MB}" =~ ^[0-9]+$ ]] || { echo "check-ci-artifacts: CI_ARTIFACT_MAX_MB must be a whole number" >&2; exit 64; }
PINS="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/ci-checksums.sha256"
[ -f "${PINS}" ] || { echo "::error title=No checksums::${PINS} is missing" >&2; exit 1; }

# A symlinked folder would not be scanned (find does not follow it) but would
# still be uploaded through it.
if [ -L "${DIR%/}" ]; then
    echo "::error title=Private material in CI artifacts::${DIR} is a symlink; not scanned. Not uploading ${DIR}." >&2
    exit 1
fi

if [ ! -d "${DIR}" ]; then
    echo "check-ci-artifacts: ${DIR} does not exist; nothing to upload"
    exit 0
fi

PINNED_SHAS=$(awk '$1 !~ /^#/ && NF == 2 { print $1 }' "${PINS}")
PINNED_NAMES=$(awk '$1 !~ /^#/ && NF == 2 { n = $2; sub(/.*\//, "", n); print n }' "${PINS}")
MAX_BYTES=$((MAX_MB * 1024 * 1024))

BAD=0 N=0
bad() {
    echo "::error title=Private material in CI artifacts::${1}: ${2}. Not uploading ${DIR}." >&2
    BAD=$((BAD + 1))
}

while IFS= read -r -d '' p; do
    rel="${p#"${DIR%/}"/}"
    if [ -L "${p}" ]; then bad "${rel}" "a symlink"; continue; fi
    [ -d "${p}" ] && continue
    if [ ! -f "${p}" ]; then bad "${rel}" "not a regular file"; continue; fi
    N=$((N + 1))
    name="$(basename "${p}")"
    case "${name,,}" in
        *.png|*.xml|*.txt|*.log|*.json) ;;
        *) bad "${rel}" "not a screenshot, UI dump or log (allowed: .png .xml .txt .log .json)"; continue ;;
    esac
    if grep -qxF -- "${name}" <<<"${PINNED_NAMES}"; then bad "${rel}" "named like a private release asset"; continue; fi
    size=$(stat -c %s "${p}")
    if [ "${size}" -gt "${MAX_BYTES}" ]; then bad "${rel}" "${size} bytes, over the ${MAX_MB} MiB cap"; continue; fi
    magic=$(head -c 6 "${p}" | od -An -tx1 -v | tr -d ' \n')
    case "${magic}" in
        504b0304*|504b0506*|504b0708*) bad "${rel}" "a ZIP archive (an APK or a JAR?)"; continue ;;
        feedfeed*) bad "${rel}" "a Java keystore"; continue ;;
        6465780a*) bad "${rel}" "a DEX file"; continue ;;
        1f8b*) bad "${rel}" "a gzip archive"; continue ;;
        fd377a585a00) bad "${rel}" "an xz archive"; continue ;;
        28b52ffd*) bad "${rel}" "a zstd archive"; continue ;;
        377abcaf271c) bad "${rel}" "a 7z archive"; continue ;;
    esac
    if [ "$(tail -c +258 "${p}" | head -c 5)" = ustar ]; then bad "${rel}" "a tar archive"; continue; fi
    if grep -qxF -- "$(sha256sum "${p}" | cut -d' ' -f1)" <<<"${PINNED_SHAS}"; then
        bad "${rel}" "identical to a private release asset"; continue
    fi
done < <(find "${DIR}" -mindepth 1 -print0)

if [ "${BAD}" != 0 ]; then
    echo "check-ci-artifacts: ${BAD} problem(s) in ${DIR}" >&2
    exit 1
fi
echo "check-ci-artifacts: ok: ${N} file(s) in ${DIR}"
