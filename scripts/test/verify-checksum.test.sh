#!/usr/bin/env bash
# Tests for scripts/verify-checksum.sh and how scripts/download-sdk.sh uses it
# (#109). The scripts run from a copy in a made-up checkout whose
# ci-checksums.sha256 pins made-up files; a stub gh first on PATH serves those
# files as release assets. No network, no real gh, no private file, nothing
# written outside a temp dir.
#
#   scripts/test/verify-checksum.test.sh
set -uo pipefail
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT

PASS=0 FAILS=0
ok() { PASS=$((PASS + 1)); echo "ok   $1"; }
bad() { FAILS=$((FAILS + 1)); echo "FAIL $1"; sed 's/^/     | /' "$W/out" 2>/dev/null | tail -8; }
expect_rc() { if [ "$2" = "$3" ]; then ok "$1: exit $2"; else bad "$1: exit $2, wanted $3"; fi; }
check() { if eval "$2"; then ok "$1"; else bad "$1"; fi; }

# A checkout with copies of the scripts under test.
C=$W/checkout
mkdir -p "$C/scripts" "$W/bin" "$W/releases/sdk-9.9.9" "$W/files"
cp "$REPO_DIR/scripts/verify-checksum.sh" "$REPO_DIR/scripts/download-sdk.sh" "$C/scripts/"

# Made-up assets and their pins.
echo "made-up main.jar" >"$W/files/main.jar"
echo "made-up apk" >"$W/files/thing.apk"
GOOD_JAR=$(sha256sum "$W/files/main.jar" | cut -d' ' -f1)
GOOD_APK=$(sha256sum "$W/files/thing.apk" | cut -d' ' -f1)
cat >"$C/scripts/ci-checksums.sha256" <<EOF
# a comment that names sdk-9.9.9/other.jar
$GOOD_JAR  sdk-9.9.9/main.jar
$GOOD_APK  rel-1/thing.apk
EOF
V=$C/scripts/verify-checksum.sh

echo "# verify-checksum.sh"
"$V" sdk-9.9.9 "$W/files/main.jar" >"$W/out" 2>&1
expect_rc "a file matching its pin" $? 0
check "...says so" 'grep -q "^sha256 ok: sdk-9.9.9/main.jar$" "$W/out"'

"$V" sdk-9.9.9 "$W/files/main.jar" >"$W/out" 2>&1 && "$V" rel-1 "$W/files/thing.apk" >>"$W/out" 2>&1
expect_rc "a second tag in the same file" $? 0

echo "other bytes" >"$W/main.jar"
BAD_SHA=$(sha256sum "$W/main.jar" | cut -d' ' -f1)
"$V" sdk-9.9.9 "$W/main.jar" >"$W/out" 2>&1
expect_rc "a file whose bytes differ" $? 1
check "...is a ::error:: naming the asset, the expected and the actual sha256" \
  'grep -q "^::error title=Checksum mismatch::sdk-9.9.9/main.jar: expected sha256 $GOOD_JAR, got $BAD_SHA " "$W/out"'

"$V" rel-1 "$W/files/main.jar" >"$W/out" 2>&1
expect_rc "the right bytes under another tag (no pin for rel-1/main.jar)" $? 1
check "...says there is no pin" 'grep -q "^::error title=No pinned checksum::rel-1/main.jar has no SHA-256" "$W/out"'

"$V" sdk-9.9.9 "$W/files/other.jar" >"$W/out" 2>&1
expect_rc "a name pinned only in a comment" $? 1
check "...the comment is not a pin" 'grep -q "No pinned checksum::sdk-9.9.9/other.jar" "$W/out"'

mkdir -p "$W/gone"
"$V" sdk-9.9.9 "$W/gone/main.jar" >"$W/out" 2>&1
expect_rc "a pinned file that is missing" $? 1
check "...says it is missing" 'grep -q "Missing download::sdk-9.9.9/main.jar" "$W/out"'

"$V" sdk-9.9.9 "$W/main.jar" "$W/files/main.jar" >"$W/out" 2>&1
expect_rc "one bad file among good ones" $? 1
check "...still checks every file" 'grep -q "Checksum mismatch" "$W/out" && grep -q "^sha256 ok: sdk-9.9.9/main.jar$" "$W/out"'

"$V" sdk-9.9.9 >"$W/out" 2>&1
expect_rc "no files" $? 64

# A PATH holding only what the script needs, with no sha256sum and no shasum ($W/nosha), and the same plus a
# shasum shim that behaves like macOS's `shasum -a 256` ($W/mac).
mkdir -p "$W/nosha" "$W/mac"
for t in bash dirname basename awk cut; do ln -s "$(command -v "$t")" "$W/nosha/$t"; ln -s "$(command -v "$t")" "$W/mac/$t"; done
REAL_SHA256SUM=$(command -v sha256sum)
cat >"$W/mac/shasum" <<EOF
#!$(command -v bash)
[ "\$1 \$2" = "-a 256" ] || { echo "shim shasum: only -a 256" >&2; exit 2; }
"$REAL_SHA256SUM" "\$3"
EOF
chmod +x "$W/mac/shasum"

PATH="$W/mac" "$V" sdk-9.9.9 "$W/files/main.jar" >"$W/out" 2>&1
expect_rc "a matching file with only shasum on PATH (a stock Mac)" $? 0
check "...says ok" 'grep -q "^sha256 ok: sdk-9.9.9/main.jar$" "$W/out"'
PATH="$W/mac" "$V" sdk-9.9.9 "$W/main.jar" >"$W/out" 2>&1
expect_rc "a mismatched file with only shasum" $? 1
check "...is a mismatch naming both hashes" 'grep -q "Checksum mismatch::sdk-9.9.9/main.jar: expected sha256 $GOOD_JAR, got $BAD_SHA " "$W/out"'

PATH="$W/nosha" "$V" sdk-9.9.9 "$W/files/main.jar" >"$W/out" 2>&1
expect_rc "no sha256sum and no shasum" $? 1
check "...is its own error, not a mismatch, and tells no one to delete anything" \
  'grep -q "^::error title=No SHA-256 tool found::" "$W/out" && ! grep -q "Checksum mismatch" "$W/out" && ! grep -qi "delete" "$W/out"'

echo "# download-sdk.sh"
# The stub gh: `auth status` succeeds; `release download TAG --repo R --pattern N --dir D` copies N from
# $W/releases/TAG/ and logs the call.
cat >"$W/bin/gh" <<'EOF'
#!/usr/bin/env bash
echo "gh $*" >>"$STUB_GH_LOG"
[ "${1:-} ${2:-}" = "auth status" ] && exit 0
[ "${1:-} ${2:-}" = "release download" ] || { echo "stub gh: unexpected call" >&2; exit 2; }
tag=$3; shift 3; pat= dir=
while [ $# -gt 0 ]; do case $1 in --pattern) pat=$2; shift ;; --dir) dir=$2; shift ;; --repo) shift ;; esac; shift; done
cp "$STUB_GH_RELEASES/$tag/$pat" "$dir/"
EOF
chmod +x "$W/bin/gh"
export STUB_GH_LOG=$W/gh.log STUB_GH_RELEASES=$W/releases PATH="$W/bin:$PATH"
D=$C/lib/sdks/9.9.9
dl() { : >"$STUB_GH_LOG"; (cd "$C" && GH_TOKEN=stub ./scripts/download-sdk.sh 9.9.9) >"$W/out" 2>&1; }
no_stage() { [ -z "$(find "$D" -name '.download.*')" ]; }

echo "corrupted on the server" >"$W/releases/sdk-9.9.9/main.jar"
dl
expect_rc "a download whose sha256 differs" $? 1
check "...is reported as a mismatch" 'grep -q "Checksum mismatch::sdk-9.9.9/main.jar" "$W/out"'
check "...and never lands at lib/sdks/<v>/main.jar, no temp dir left" '[ ! -e "$D/main.jar" ] && no_stage'

cp "$W/files/main.jar" "$W/releases/sdk-9.9.9/main.jar"
dl
expect_rc "a download matching its pin" $? 0
check "...is moved into place, no temp dir left" 'cmp -s "$W/files/main.jar" "$D/main.jar" && no_stage'

dl
expect_rc "a second run with a good main.jar there" $? 0
check "...is verified and not downloaded again" 'grep -q "^sha256 ok" "$W/out" && grep -q "Already exists" "$W/out" && ! grep -q "release download" "$STUB_GH_LOG"'

echo "edited" >"$D/main.jar"
dl
expect_rc "an existing main.jar whose sha256 differs" $? 1
check "...fails as a mismatch without downloading" 'grep -q "Checksum mismatch" "$W/out" && ! grep -q "release download" "$STUB_GH_LOG"'

echo
echo "$PASS passed, $FAILS failed"
[ "$FAILS" = 0 ]
