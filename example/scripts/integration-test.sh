#!/bin/bash
# Integration test runner for atak-reactive example plugin
# Requires: emulator running, ATAK loaded, plugin installed
#
# The tests run when the user navigates to the Test tab in the plugin.
# This script waits for the results in logcat.
#
# Usage:
#   1. Open the plugin in ATAK and tap the Test tab
#   2. Run: cd example && ./scripts/integration-test.sh
set -e

# CI overrides this (ci-e2e.sh): a cold ATAK in an emulator is slower (#105).
TIMEOUT=${TIMEOUT:-30}

echo "=== atak-reactive integration test ==="

# Check emulator
if ! adb devices | grep -q "emulator"; then
    echo "ERROR: No emulator found"
    exit 1
fi

# Check ATAK running
if ! adb shell pidof com.atakmap.app.civ > /dev/null 2>&1; then
    echo "ERROR: ATAK is not running"
    exit 1
fi

adb logcat -c
echo "Tap the Test tab in the plugin."
echo "Waiting for results (${TIMEOUT}s timeout)..."

ELAPSED=0
while [ $ELAPSED -lt $TIMEOUT ]; do
    if adb logcat -d | grep -q "INTEGRATION_TEST:COMPLETE"; then
        break
    fi
    sleep 1
    ELAPSED=$((ELAPSED + 1))
done

echo ""
echo "--- Results ---"
adb logcat -d | grep "INTEGRATION_TEST" | sed 's/.*INTEGRATION_TEST/  /' || true
echo ""

# The preference tests write booleans and numbers. Reading those through the
# String getter (#65) logs this from inside ATAK while still delivering
# something to JS, so the log is checked as well as the results. Checked
# before the timeout so a stalled run still reports it.
PREF_ERRORS=$(adb logcat -d | grep -c "Failed to get preference string" || true)
if [ "$PREF_ERRORS" != "0" ]; then
    echo "FAILED: ${PREF_ERRORS} 'Failed to get preference string' errors in logcat"
    adb logcat -d | grep -A2 "Failed to get preference string" | head -9
    exit 1
fi

COMPLETE=$(adb logcat -d | grep "INTEGRATION_TEST:COMPLETE" | head -1 || true)
if [ -z "$COMPLETE" ]; then
    echo "TIMEOUT: Tests did not complete within ${TIMEOUT}s"
    exit 1
fi

# COMPLETE:<passed>/<total> passed, <expected> expected. The page works out
# <expected> from what it found on the device (testPlan.ts), and logs a
# PHASE:<phase>:<ran>/<expected> line for each phase before COMPLETE (#107).
# A result that silently stops being recorded leaves its phase short, so the
# run fails even though every result that did run passed.
COUNTS=$(echo "$COMPLETE" | grep -oP '\d+/\d+' | head -1)
PASS=$(echo "$COUNTS" | cut -d/ -f1)
TOTAL=$(echo "$COUNTS" | cut -d/ -f2)
EXPECTED=$(echo "$COMPLETE" | grep -oP '\d+(?= expected)' | head -1 || true)

FAILED=0
if [ -z "$COUNTS" ]; then
    echo "FAILED: no <passed>/<total> in: $COMPLETE"
    exit 1
fi
if [ "$TOTAL" -eq 0 ]; then
    echo "FAILED: no tests ran (0 results)"
    FAILED=1
fi
if [ -z "$EXPECTED" ]; then
    echo "FAILED: COMPLETE does not say how many tests were expected, so the count can't be checked"
    FAILED=1
elif [ "$TOTAL" != "$EXPECTED" ]; then
    echo "FAILED: ${TOTAL} tests ran, ${EXPECTED} expected"
    FAILED=1
fi

PHASES=$(adb logcat -d | grep -oP 'INTEGRATION_TEST:PHASE:\K\w+:\d+/\d+' || true)
if [ -z "$PHASES" ]; then
    echo "FAILED: no per-phase counts (INTEGRATION_TEST:PHASE lines) in logcat"
    FAILED=1
fi
for line in $PHASES; do
    name=${line%%:*}
    ran=${line#*:}; ran=${ran%/*}
    want=${line##*/}
    if [ "$ran" != "$want" ]; then
        echo "FAILED: phase '${name}' ran ${ran} of ${want} expected tests"
        FAILED=1
    fi
done

if [ "$PASS" != "$TOTAL" ]; then
    echo "TESTS FAILED ($COUNTS)"
    exit 1
fi
if [ $FAILED != 0 ]; then
    echo "TESTS FAILED ($COUNTS passed, but the count is wrong)"
    exit 1
fi
echo "ALL TESTS PASSED ($COUNTS, ${EXPECTED} expected)"
exit 0
