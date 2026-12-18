#!/usr/bin/env bash
# Runs the example's Test tab against ATAK in a booted emulator, with no one at
# the screen (#105). .github/workflows/e2e-emulator.yml runs it on a throwaway
# AVD. It changes device settings it never restores (disables Pixel Launcher,
# hides error dialogs, turns animations off), so don't point it at an emulator
# you keep; on one, `adb shell pm enable com.google.android.apps.nexuslauncher`
# undoes the launcher change.
#
# Usage: ci-e2e.sh <atak.apk> <plugin.apk>
# Env:   ART          where screenshots, UI dumps and logcat go (default ./e2e-artifacts)
#        E2E_TIMEOUT  seconds integration-test.sh waits for COMPLETE (default 180)
#
# The plugin must be built with EXAMPLE_BENCHMARKS=true: its BENCH receiver is
# how the panel is opened from adb.
#
# Everything on screen is found through `uiautomator dump` by text or resource
# id, never by fixed coordinates, so the AVD's screen size does not matter.
set -uo pipefail

ATAK_APK="${1:?usage: ci-e2e.sh <atak.apk> <plugin.apk>}"
PLUGIN_APK="${2:?usage: ci-e2e.sh <atak.apk> <plugin.apk>}"
ART="${ART:-$PWD/e2e-artifacts}"
PKG=com.atakmap.app.civ
LOADED='Reactive example component initialized'
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$ART"

t0=$(date +%s)
stamp() { echo "[+$(( $(date +%s) - t0 ))s] $*"; }
# Every adb call is bounded, so a wedged emulator fails the step instead of
# hanging it until the job timeout.
a() { timeout 60 adb "$@"; }

shot() { timeout 30 adb exec-out screencap -p > "$ART/$1.png" 2>/dev/null || true; }
dump() {
    timeout 30 adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || return 1
    timeout 30 adb exec-out cat /sdcard/ui.xml > "$ART/$1.xml" 2>/dev/null
}

# Queries over a dump, inline so the script stays one file.
#   find  <dump> <regex>  "x y label" of the first node whose text, content-desc
#                         or resource-id fully matches, or nothing
#   toggle <dump> <regex> "x y" of the checkbox on the row of the matching text
#   swipe <dump> <regex>  "x1 y1 x2 y2", an upward swipe inside the matching
#                         scrollable view
#   texts <dump>          the visible text, for the log
ui() {
    python3 - "$1" "$ART/$2.xml" "${3:-}" <<'PY'
import re, sys, xml.etree.ElementTree as ET
op, path, arg = sys.argv[1:4]
try:
    nodes = list(ET.parse(path).getroot().iter('node'))
except Exception:
    sys.exit(0)
def box(n):
    return list(map(int, re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', n.get('bounds')).groups()))
def match(n, keys=('text', 'content-desc', 'resource-id')):
    return any(re.fullmatch(arg, (n.get(k) or '').strip()) for k in keys if n.get(k))
if op == 'find':
    for n in nodes:
        if match(n):
            x1, y1, x2, y2 = box(n)
            label = n.get('text') or n.get('content-desc') or n.get('resource-id')
            print((x1 + x2) // 2, (y1 + y2) // 2, label)
            break
elif op == 'toggle':
    label = next((n for n in nodes if match(n, ('text',))), None)
    if label is None:
        sys.exit(0)
    _, ly1, _, ly2 = box(label)
    cy = (ly1 + ly2) // 2
    for n in nodes:
        if n.get('checkable') == 'true':
            x1, y1, x2, y2 = box(n)
            if y1 - 40 <= cy <= y2 + 40:
                print((x1 + x2) // 2, (y1 + y2) // 2)
                break
elif op == 'swipe':
    for n in nodes:
        if n.get('scrollable') == 'true' and match(n):
            x1, y1, x2, y2 = box(n)
            h = y2 - y1
            print((x1 + x2) // 2, y1 + h * 85 // 100, (x1 + x2) // 2, y1 + h * 15 // 100)
            break
elif op == 'texts':
    seen = []
    for n in nodes:
        for k in ('text', 'content-desc'):
            v = (n.get(k) or '').strip()
            if v and v not in seen:
                seen.append(v)
    print(' | '.join(seen)[:400])
PY
}

tap() { a shell input tap "$1" "$2"; }

finish() {
    shot final
    dump final || true
    stamp "finished: exit $1"
    kill "$LOGCAT_PID" 2>/dev/null || true
    exit "$1"
}
LOGCAT_PID=

# --- Device ---
a shell settings put global window_animation_scale 0
a shell settings put global transition_animation_scale 0
a shell settings put global animator_duration_scale 0
a shell svc power stayon true
a shell input keyevent KEYCODE_WAKEUP
a shell wm dismiss-keyguard 2>/dev/null || true
# Under ATAK's startup load Pixel Launcher (and at times ATAK) hit ANRs, and the
# "isn't responding" dialog covered ATAK's own dialogs: with the default two
# emulator cores that failed 5 of 6 runs. ATAK runs fullscreen, so the launcher
# is not needed, and error dialogs are hidden. "Wait" is still in the buttons
# below in case one gets through.
a shell pm disable-user --user 0 com.google.android.apps.nexuslauncher >/dev/null || true
a shell settings put global hide_error_dialogs 1 || true
# Let SystemUI settle after the PACKAGE_CHANGED before anything is launched.
sleep 10

# --- Install ---
stamp "installing ATAK"
timeout 600 adb install -r -g "$ATAK_APK" || finish 10
stamp "installing the example"
timeout 300 adb install -r -g "$PLUGIN_APK" || finish 11
# What install -g does not grant.
a shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
a shell dumpsys deviceidle whitelist +"$PKG" >/dev/null || true

a logcat -c
timeout 3600 adb logcat -v threadtime > "$ART/logcat.txt" 2>&1 &
LOGCAT_PID=$!

# --- First run ---
# ATAK shows its EULA ("I agree.") and TAK Device Setup ("Done"); Android may
# show permission or ANR dialogs. Tap through whatever matches until the map's
# menu button is up and nothing has needed a tap for two checks in a row.
stamp "launching ATAK"
a shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null
sleep 5
BUTTONS='(?i)(I agree|accept|ok|allow|while using the app|only this time|continue|next|done|yes|load|got it|skip|wait)\.?'
quiet=0
deadline=$(( $(date +%s) + 420 ))
i=0
while [ "$(date +%s)" -lt $deadline ]; do
    i=$((i + 1))
    # ATAK shuts itself down when its EULA dialog is dismissed without an
    # answer, which a SystemUI restart can do: SystemUI has crashed on the
    # PACKAGE_CHANGED from the launcher change above. Launch it again.
    if [ -z "$(a shell pidof "$PKG" | tr -d '\r')" ]; then
        stamp "ATAK is not running; launching it again"
        a shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null
        quiet=0
        sleep 5
        continue
    fi
    dump "first-$i" || { sleep 3; continue; }
    hit=$(ui find "first-$i" "$BUTTONS")
    if [ -n "$hit" ]; then
        shot "first-$i"
        stamp "first run: tap '${hit#* * }' on: $(ui texts "first-$i")"
        tap $hit
        quiet=0
        sleep 2
        continue
    fi
    if [ -n "$(ui find "first-$i" '.*:id/tak_nav_menu_button')" ]; then
        quiet=$((quiet + 1))
        [ $quiet -ge 2 ] && break
    fi
    rm -f "$ART/first-$i.xml"
    sleep 3
done
[ $quiet -ge 2 ] || { stamp "ATAK's map never came up"; finish 20; }
stamp "map is up"

# --- Load the plugin ---
# A sideloaded plugin starts unloaded (AtakPluginRegistry: "!should load"). Load
# it the way a user would: Tools > Plugins, tick it, confirm Load.
if ! grep -q "$LOADED" "$ART/logcat.txt"; then
    dump map
    hit=$(ui find map '.*:id/tak_nav_menu_button')
    [ -n "$hit" ] && tap $hit
    sleep 3
    # The Tools grid is alphabetical and Plugins is below the fold.
    for k in 1 2 3 4 5 6 7 8; do
        dump "tools-$k"
        hit=$(ui find "tools-$k" '(?i)plugins')
        [ -n "$hit" ] && break
        sw=$(ui swipe "tools-$k" '.*:id/tools_list')
        [ -n "$sw" ] || break
        a shell input swipe $sw 400
        sleep 1
    done
    [ -n "$hit" ] || { stamp "no Plugins in Tools: $(ui texts "tools-$k")"; finish 21; }
    tap $hit

    LABEL='ATAK Reactive Example.*'
    for k in 1 2 3 4 5 6 7 8 9 10; do
        sleep 3
        dump "plugins-$k"
        hit=$(ui toggle "plugins-$k" "$LABEL")
        [ -n "$hit" ] && break
        # A plugin installed since the list was built shows up after a sync.
        sync=$(ui find "plugins-$k" '(?i)sync now')
        [ -n "$sync" ] && tap $sync
    done
    shot plugins
    [ -n "$hit" ] || { stamp "the example is not in Plugins: $(ui texts "plugins-$k")"; finish 22; }
    stamp "ticking the example in Plugins"
    tap $hit

    for k in $(seq 1 30); do
        grep -q "$LOADED" "$ART/logcat.txt" && break
        sleep 3
        dump "load-$k" || continue
        hit=$(ui find "load-$k" "$BUTTONS")
        [ -n "$hit" ] && { stamp "load: tap '${hit#* * }' on: $(ui texts "load-$k")"; tap $hit; }
    done
    a shell input keyevent KEYCODE_BACK
    sleep 2
fi
grep -q "$LOADED" "$ART/logcat.txt" || {
    stamp "the example never loaded"
    grep -E "AtakPluginRegistry|atakreactive" "$ART/logcat.txt" | grep -v "Could not open plugin.xml" | tail -30
    finish 23
}
stamp "the example is loaded"

# --- Run the Test tab ---
a shell am broadcast -p "$PKG" -a dev.atakreactive.example.BENCH --es op react >/dev/null
hit=
for k in $(seq 1 60); do
    sleep 2
    grep -q "ReactiveDropDown" "$ART/logcat.txt" || continue
    dump panel || continue
    hit=$(ui find panel 'Test')
    [ -n "$hit" ] && break
done
shot panel
[ -n "$hit" ] || { stamp "the panel has no Test tab: $(ui texts panel)"; finish 30; }

# integration-test.sh clears logcat and then waits for COMPLETE, so it has to be
# running before the tab is tapped.
TIMEOUT="${E2E_TIMEOUT:-180}" bash "$HERE/integration-test.sh" > "$ART/integration-test.txt" 2>&1 &
TEST_PID=$!
# Tap only once it has cleared logcat: tapped earlier, the clear could wipe the
# start of the run, including the #65 errors it checks for.
# If it never gets there, fail rather than tap anyway: its clear would then
# land after the tap.
ready=0
for k in $(seq 1 60); do
    grep -q "Waiting for results" "$ART/integration-test.txt" && { ready=1; break; }
    kill -0 $TEST_PID 2>/dev/null || break
    sleep 1
done
if [ $ready = 0 ]; then
    kill $TEST_PID 2>/dev/null
    cat "$ART/integration-test.txt"
    stamp "integration-test.sh never reached 'Waiting for results'; not tapping Test"
    finish 31
fi
stamp "tapping Test"
tap $hit
wait $TEST_PID
rc=$?
cat "$ART/integration-test.txt"

# integration-test.sh checks for the #65 errors in logcat's ring buffer, which
# on a busy emulator can have dropped the earliest ones by the time it looks.
# The streamed log has the whole run, so check that as well.
PREF_ERRORS=$(grep -c "Failed to get preference string" "$ART/logcat.txt" || true)
if [ "$PREF_ERRORS" != "0" ]; then
    echo "FAILED: ${PREF_ERRORS} 'Failed to get preference string' errors in the streamed logcat (#65)"
    grep -A2 "Failed to get preference string" "$ART/logcat.txt" | head -9
    [ $rc = 0 ] && rc=40
fi
finish $rc
