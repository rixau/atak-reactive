#!/usr/bin/env bash
# Tests for scripts/check-ci-artifacts.sh (#109), on made-up artifact folders.
# The script runs from a copy in a made-up checkout whose ci-checksums.sha256
# pins made-up "private" files. No network, no private file, nothing written
# outside a temp dir.
#
#   scripts/test/check-ci-artifacts.test.sh
set -uo pipefail
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT

PASS=0 FAILS=0
ok() { PASS=$((PASS + 1)); echo "ok   $1"; }
bad() { FAILS=$((FAILS + 1)); echo "FAIL $1"; sed 's/^/     | /' "$W/out" 2>/dev/null | tail -8; }
expect_rc() { if [ "$2" = "$3" ]; then ok "$1: exit $2"; else bad "$1: exit $2, wanted $3"; fi; }
check() { if eval "$2"; then ok "$1"; else bad "$1"; fi; }

C=$W/checkout
mkdir -p "$C/scripts"
cp "$REPO_DIR/scripts/check-ci-artifacts.sh" "$C/scripts/"
# A made-up private text file, pinned like proguard-release-keep.txt is.
echo "made-up private keep rules" >"$W/keep-rules.txt"
SECRET_LINE="made-up private keep rules"
cat >"$C/scripts/ci-checksums.sha256" <<EOF
$(sha256sum "$W/keep-rules.txt" | cut -d' ' -f1)  sdk-9.9.9/keep-rules.txt
0000000000000000000000000000000000000000000000000000000000000000  sdk-9.9.9/android_keystore
EOF
G=$C/scripts/check-ci-artifacts.sh

# A folder like a real e2e run's: screenshots, UI dumps, logcat, test output.
clean() {
    rm -rf "$W/art"; mkdir -p "$W/art"
    printf '\x89PNG\r\n\x1a\nmade-up' >"$W/art/final.png"
    echo '<?xml version="1.0"?><hierarchy/>' >"$W/art/final.xml"
    echo "12-19 00:06:12.129  5507  5770 D Tag: line" >"$W/art/logcat.txt"
    echo "=== atak-reactive integration test ===" >"$W/art/integration-test.txt"
}
run() { "$G" "$W/art" >"$W/out" 2>&1; }
refused() { # name reason-regex: the run failed with a ::error:: naming that file and reason
    grep -qE "^::error title=Private material in CI artifacts::$1: .*$2" "$W/out"
}

clean; run
expect_rc "a folder like a real run's" $? 0
check "...counts its files" 'grep -q "ok: 4 file(s)" "$W/out"'

"$G" "$W/nope" >"$W/out" 2>&1
expect_rc "no folder (the job failed before making one)" $? 0

mkdir -p "$W/empty"; "$G" "$W/empty" >"$W/out" 2>&1
expect_rc "an empty folder" $? 0

clean; mkdir "$W/art/sub"; cp "$W/art/final.png" "$W/art/sub/x.png"; run
expect_rc "a screenshot in a subfolder" $? 0

clean; printf 'PK\x03\x04made-up' >"$W/art/atak-civ.apk"; run
expect_rc "an APK" $? 1
check "...names it and does not upload" 'refused atak-civ.apk "not a screenshot" && grep -q "Not uploading" "$W/out"'

clean; printf 'PK\x03\x04made-up' >"$W/art/main.jar"; run
expect_rc "a jar" $? 1

clean; printf 'PK\x03\x04made-up' >"$W/art/bundle.zip"; run
expect_rc "a zip" $? 1

clean; printf 'PK\x03\x04made-up jar contents' >"$W/art/renamed.txt"; run
expect_rc "a ZIP renamed to .txt" $? 1
check "...is caught by its contents" 'refused renamed.txt "a ZIP archive"'

clean; printf '\xfe\xed\xfe\xed\x00\x00\x00\x02' >"$W/art/keys.xml"; run
expect_rc "a Java keystore renamed to .xml" $? 1
check "...is caught by its contents" 'refused keys.xml "a Java keystore"'

clean; printf 'dex\n035\0' >"$W/art/classes.log"; run
expect_rc "a DEX file renamed to .log" $? 1

clean; printf '\x1f\x8b\x08\x00made-up' >"$W/art/logs.txt"; run
expect_rc "a gzip archive named .txt" $? 1
check "...is caught by its contents" 'refused logs.txt "a gzip archive"'

clean; printf '\xfd7zXZ\x00made-up' >"$W/art/a.log"; run
expect_rc "an xz archive named .log" $? 1
check "...is caught by its contents" 'refused a.log "an xz archive"'

clean; printf '\x28\xb5\x2f\xfdmade-up' >"$W/art/b.json"; run
expect_rc "a zstd archive named .json" $? 1
check "...is caught by its contents" 'refused b.json "a zstd archive"'

clean; printf '7z\xbc\xaf\x27\x1cmade-up' >"$W/art/c.xml"; run
expect_rc "a 7z archive named .xml" $? 1
check "...is caught by its contents" 'refused c.xml "a 7z archive"'

clean; mkdir -p "$W/tarsrc"; echo "made-up" >"$W/tarsrc/f"; tar -C "$W/tarsrc" -cf "$W/art/d.txt" f; run
expect_rc "a real tar archive named .txt" $? 1
check "...is caught by ustar at offset 257" 'refused d.txt "a tar archive"'

clean; echo x >"$W/art/android_keystore"; run
expect_rc "a file with no extension (android_keystore)" $? 1
check "...is refused" 'refused android_keystore "not a screenshot"'

clean; cp "$W/keep-rules.txt" "$W/art/renamed-rules.txt"; run
expect_rc "a pinned private file under another name" $? 1
check "...is caught by its sha256" 'refused renamed-rules.txt "identical to a private release asset"'
check "...and its contents are never printed" '! grep -qF "$SECRET_LINE" "$W/out"'

clean; echo "different" >"$W/art/keep-rules.txt"; run
expect_rc "a file named like a pinned asset" $? 1
check "...is caught by its name" 'refused keep-rules.txt "named like a private release asset"'

clean; ln -s /etc/hostname "$W/art/link.txt"; run
expect_rc "a symlink" $? 1
check "...is refused as a symlink" 'refused link.txt "a symlink"'

clean; head -c $((2 * 1024 * 1024 + 1)) /dev/zero >"$W/art/logcat-big.txt"; CI_ARTIFACT_MAX_MB=2 "$G" "$W/art" >"$W/out" 2>&1
expect_rc "a file over the size cap" $? 1
check "...says it is over the cap" 'refused logcat-big.txt "over the 2 MiB cap"'
clean; head -c $((2 * 1024 * 1024)) /dev/zero >"$W/art/logcat-big.txt"; CI_ARTIFACT_MAX_MB=2 "$G" "$W/art" >"$W/out" 2>&1
expect_rc "a file exactly at the cap" $? 0

clean; printf 'PK\x03\x04' >"$W/art/a.apk"; printf 'PK\x03\x04' >"$W/art/b.jar"; run
expect_rc "two bad files" $? 1
check "...both reported" 'refused a.apk "" && refused b.jar "" && grep -q "2 problem(s)" "$W/out"'

clean; mkdir -p "$W/real"; printf 'PK\x03\x04' >"$W/real/x.apk"; ln -s "$W/real" "$W/linked"
"$G" "$W/linked" >"$W/out" 2>&1
expect_rc "an artifact folder that is itself a symlink" $? 1
check "...is refused without being scanned" 'grep -q "linked is a symlink; not scanned" "$W/out"'
"$G" "$W/linked/" >"$W/out" 2>&1
expect_rc "...also when given with a trailing slash" $? 1

"$G" >"$W/out" 2>&1
expect_rc "no argument" $? 64

echo
echo "$PASS passed, $FAILS failed"
[ "$FAILS" = 0 ]
