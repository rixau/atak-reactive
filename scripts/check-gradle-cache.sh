#!/usr/bin/env bash
# Checks that no GitHub Actions job which handles private ATAK SDK files saves
# a Gradle cache, so proprietary build inputs stay out of shared caches.
#
# Usage: scripts/check-gradle-cache.sh [workflow.yml...]
#        (default: .github/workflows/*.yml and *.yaml)
#
# A job handles private files when it mentions download-sdk.sh,
# build-example.sh, CI_SDK_TOKEN, tak-ci-resources (or atak-ci-resources) or
# atakSdkPath, or its workflow-wide `env:` does. Such a job must not:
#   - use gradle/actions/setup-gradle, gradle/actions/dependency-submission,
#     gradle/actions itself or gradle/gradle-build-action without
#     `cache-disabled: true` in that step;
#   - use actions/setup-java with `cache: gradle`;
#   - use actions/cache (or actions/cache/save) on a path under .gradle.
# Jobs that handle no private files may cache as they like.
#
# Each problem is reported as a GitHub Actions ::error:: naming the file and
# job. Exit 0 if none, else 1; 64 on bad usage.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if [ "$#" -eq 0 ]; then
    shopt -s nullglob
    set -- "${ROOT}"/.github/workflows/*.yml "${ROOT}"/.github/workflows/*.yaml
    shopt -u nullglob
    [ "$#" -gt 0 ] || { echo "check-gradle-cache: no workflow files found" >&2; exit 64; }
fi

rc=0
jobs_checked=0
for f in "$@"; do
    [ -f "$f" ] || { echo "check-gradle-cache: no such file: $f" >&2; exit 64; }
    out=$(awk -v FILE="${f#"${ROOT}"/}" '
        function indent_of(s) { match(s, /^ */); return RLENGTH }
        # Drops a trailing comment: a # at the start or after whitespace, so a
        # commented-out `cache-disabled: true` does not count. A " #" inside a
        # quoted string is dropped too, so the private-file markers are looked
        # for in the whole line instead.
        function strip(s) { sub(/(^|[ \t])#.*$/, "", s); return s }
        function is_private(s) {
            return s ~ /download-sdk\.sh|build-example\.sh|CI_SDK_TOKEN|tak-ci-resources|atakSdkPath/
        }
        function end_step() {
            if (step == "") return
            if (step ~ /uses:[ \t]*["\047]?gradle\/(actions(\/(setup-gradle|dependency-submission))?|gradle-build-action)@/ &&
                step !~ /\ncache-disabled:[ \t]*["\047]?true["\047]?[ \t]*\n/)
                problems = problems "a Gradle action without cache-disabled: true\n"
            if (step ~ /uses:[ \t]*["\047]?actions\/setup-java@/ &&
                step ~ /\ncache:[ \t]*["\047]?gradle/)
                problems = problems "setup-java with cache: gradle\n"
            if (step ~ /uses:[ \t]*["\047]?actions\/cache(\/save)?@/ && step ~ /\.gradle/)
                problems = problems "actions/cache on a .gradle path\n"
            step = ""
        }
        function end_job() {
            end_step()
            if (job != "") {
                checked++
                if ((priv || wf_priv) && problems != "") {
                    n = split(problems, p, "\n")
                    for (i = 1; i <= n; i++) if (p[i] != "")
                        printf "::error title=Gradle cache in a private job::%s: job %s handles private SDK files but has %s\n", FILE, job, p[i]
                }
            }
            job = ""; priv = 0; problems = ""; step_ind = -1; in_steps = 0
        }
        BEGIN { in_jobs = 0; job_ind = -1; job = ""; step = ""; step_ind = -1 }
        {
            line = strip($0)
            if (line ~ /^[ \t]*$/) next
            ind = indent_of(line)
            body = substr(line, ind + 1)
            raw = substr($0, ind + 1)
            if (ind == 0) {
                end_job()
                in_jobs = (body ~ /^jobs:/)
                in_env = (body ~ /^env:/)
                if (in_env && is_private(raw)) wf_priv = 1
                next
            }
            if (!in_jobs) { if (in_env && is_private(raw)) wf_priv = 1; next }
            if (job_ind < 0) job_ind = ind
            if (ind <= job_ind) {
                end_job()
                if (ind == job_ind) { job = body; sub(/:.*/, "", job) }
                next
            }
            if (is_private(raw)) priv = 1
            if (body ~ /^steps:/) { end_step(); in_steps = 1; step_ind = -1; next }
            if (in_steps) {
                if (step_ind < 0 && body ~ /^- /) step_ind = ind
                if (step_ind >= 0 && ind < step_ind) { end_step(); in_steps = 0 }
                else if (ind == step_ind && body ~ /^- /) { end_step(); body = substr(body, 3); sub(/^ */, "", body) }
            }
            if (in_steps) step = step "\n" body "\n"
        }
        END { end_job(); print "checked " checked + 0 }
    ' "$f")
    n=$(printf '%s\n' "$out" | sed -n 's/^checked //p')
    jobs_checked=$((jobs_checked + ${n:-0}))
    if printf '%s\n' "$out" | grep -q '^::error'; then
        printf '%s\n' "$out" | grep '^::error' >&2
        rc=1
    fi
done

if [ "$rc" = 0 ]; then
    echo "ok: ${jobs_checked} job(s) in $# workflow file(s); no private job saves a Gradle cache"
else
    echo "Set cache-disabled: true on setup-gradle (and drop any other Gradle cache) in the jobs above." >&2
fi
exit "$rc"
