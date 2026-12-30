#!/usr/bin/env bash
# Tests for example/scripts/integration-test.sh's result check (#107): a run
# whose per-phase counts differ from the Test page's plan must fail, and name
# the phase, even when every result that did run passed.
#
# The logcat fed to the script is built by the page's own counting code,
# example/web/src/pages/testPlan.ts, loaded in Node with type stripping (Node
# 22). A stub adb serves it. No device, no network.
#
#   scripts/test/integration-test.test.sh
set -uo pipefail
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$REPO_DIR/example/scripts/integration-test.sh"
PLAN="$REPO_DIR/example/web/src/pages/testPlan.ts"
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT

PASS=0 FAILS=0
ok() { PASS=$((PASS + 1)); echo "ok   $1"; }
bad() { FAILS=$((FAILS + 1)); echo "FAIL $1"; sed 's/^/     | /' "$W/out" 2>/dev/null | tail -12; }
expect_rc() { if [ "$2" = "$3" ]; then ok "$1: exit $2"; else bad "$1: exit $2, wanted $3"; fi; }
check() { if eval "$2"; then ok "$1"; else bad "$1"; fi; }
has() { grep -qF -- "$1" "$W/out"; }

# A stub adb: an emulator is attached, ATAK is running, and `logcat -d` prints
# $W/logcat.
mkdir -p "$W/bin"
cat >"$W/bin/adb" <<EOF
#!/usr/bin/env bash
case "\$1 \${2:-}" in
    "devices "*) printf 'List of devices attached\nemulator-5554\tdevice\n' ;;
    "shell pidof") echo 1234 ;;
    "logcat -c") ;;
    "logcat -d") cat "$W/logcat" 2>/dev/null ;;
    *) echo "stub adb: unexpected: \$*" >&2; exit 1 ;;
esac
EOF
chmod +x "$W/bin/adb"

# Writes $W/logcat for a run, from testPlan.ts:
#   contacts  the contacts the page saw (a number, or null if the phase never ran)
#   edits     space-separated changes to a full run's results:
#               -<phase>   one result of <phase> never recorded
#               +<phase>   one extra result in <phase>
#               !<phase>   one result of <phase> failed
#               none       no results at all
# Each line is in the format ReactiveDropDown logs, console source included.
logcat() {
    CONTACTS="$1" EDITS="${2:-}" PLAN_URL="file://$PLAN" \
    node --experimental-strip-types --no-warnings --input-type=module -e '
const { TEST_PLAN, summarize, reportLines } = await import(process.env.PLAN_URL);
const facts = { contacts: JSON.parse(process.env.CONTACTS), bundled: true };
let results = Object.keys(TEST_PLAN).flatMap(phase =>
  Array.from({ length: TEST_PLAN[phase](facts) }, () => ({ phase, pass: true })));
for (const e of process.env.EDITS.split(" ").filter(Boolean)) {
  const phase = e.slice(1);
  if (e === "none") results = [];
  else if (e[0] === "-") results.splice(results.findIndex(r => r.phase === phase), 1);
  else if (e[0] === "+") results.push({ phase, pass: true });
  else if (e[0] === "!") results.find(r => r.phase === phase).pass = false;
}
// As ReactiveDropDown logs them; the source URL has a digit/digit in it.
const line = s => `12-19 12:12:48.968  5317  5317 D ReactiveDropDown: [JS LOG] ${s} (https://appassets.androidplatform.net/assets/web/assets/index-B9x2/1.js:61)`;
for (const r of results) console.log(line(`INTEGRATION_TEST:${r.pass ? "PASS" : "FAIL"}:a test`));
for (const l of reportLines(summarize(results, facts))) console.log(line(l));
' >"$W/logcat" || { echo "could not build the logcat fixture"; exit 1; }
}
run() { PATH="$W/bin:$PATH" TIMEOUT=2 bash "$SCRIPT" >"$W/out" 2>&1; }

# --- Full runs pass ---
logcat 25; run
expect_rc "a full run with contacts" $? 0
check "...reports the count and the expected count" 'has "ALL TESTS PASSED (87/87, 87 expected)"'
check "...logs a line per phase" '[ "$(grep -c "INTEGRATION_TEST:PHASE:" "$W/logcat")" = 14 ]'

logcat 0; run
expect_rc "a full run with no contacts (one check fewer)" $? 0
check "...expects 86" 'has "ALL TESTS PASSED (86/86, 86 expected)"'

# --- A result that silently drops out fails the run ---
logcat 25 "-chat"; run
expect_rc "one chat result never recorded" $? 1
check "...names the phase that came up short" 'has "phase '"'"'chat'"'"' ran 4 of 5 expected tests"'
check "...says how many ran and how many were expected" 'has "86 tests ran, 87 expected"'
check "...does not claim success" '! has "ALL TESTS PASSED"'

logcat 25 "-contacts"; run
expect_rc "useContact dropped while contacts exist" $? 1
check "...names contacts" 'has "phase '"'"'contacts'"'"' ran 2 of 3 expected tests"'

logcat 25 "-setup"; run
expect_rc "a phase 1 check never recorded" $? 1
check "...names setup" 'has "phase '"'"'setup'"'"' ran 20 of 21 expected tests"'

logcat 25 "-prefTypes -customBridge"; run
expect_rc "two async groups short" $? 1
check "...names both" 'has "phase '"'"'prefTypes'"'"'" && has "phase '"'"'customBridge'"'"'"'

logcat 25 "+route"; run
expect_rc "an extra result in a phase" $? 1
check "...names it" 'has "phase '"'"'route'"'"' ran 9 of 8 expected tests"'

# The contacts phase never ran (#80): its expectation falls back to the
# no-contacts count, and it still shows up short.
logcat null "-contacts -contacts"; run
expect_rc "the contacts phase never ran" $? 1
check "...names contacts" 'has "phase '"'"'contacts'"'"' ran 0 of 2 expected tests"'

# --- No results at all ---
logcat 25 "none"; run
expect_rc "a run that reports 0 tests" $? 1
check "...says none ran" 'has "no tests ran"'

# --- Failures still fail, with the count right ---
logcat 25 "!marker"; run
expect_rc "one failed result" $? 1
check "...reports pass/total" 'has "TESTS FAILED (86/87)"'

logcat 25 "!marker -shape"; run
expect_rc "a failure and a missing result" $? 1
check "...reports both" 'has "TESTS FAILED (85/86)" && has "phase '"'"'shape'"'"' ran 4 of 5"'

# --- Output the check cannot trust ---
logcat 25; sed -i 's/ passed, [0-9]* expected/ passed/' "$W/logcat"; run
expect_rc "COMPLETE without an expected count (the old format)" $? 1
check "...says so" 'has "does not say how many tests were expected"'

logcat 25; sed -i '/INTEGRATION_TEST:PHASE:/d' "$W/logcat"; run
expect_rc "no per-phase lines" $? 1
check "...says so" 'has "no per-phase counts"'

logcat 25; sed -i '/INTEGRATION_TEST:COMPLETE/d' "$W/logcat"; run
expect_rc "no COMPLETE" $? 1
check "...times out" 'has "TIMEOUT"'

echo
echo "$PASS passed, $FAILS failed"
[ "$FAILS" = 0 ]
