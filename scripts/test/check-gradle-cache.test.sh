#!/usr/bin/env bash
# Tests for scripts/check-gradle-cache.sh, on made-up workflow files, plus one
# run over the repo's real workflows. Runs under every awk found (mawk, gawk,
# busybox), since runners and laptops differ. No network, nothing written
# outside a temp dir.
#
#   scripts/test/check-gradle-cache.test.sh
set -uo pipefail
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
G="$REPO_DIR/scripts/check-gradle-cache.sh"
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT

PASS=0 FAILS=0
ok() { PASS=$((PASS + 1)); echo "ok   $1"; }
bad() { FAILS=$((FAILS + 1)); echo "FAIL $1"; sed 's/^/     | /' "$W/out" 2>/dev/null | tail -8; }
expect_rc() { if [ "$2" = "$3" ]; then ok "$1: exit $2"; else bad "$1: exit $2, wanted $3"; fi; }
check() { if eval "$2"; then ok "$1"; else bad "$1"; fi; }

# wf <name> <yaml>: writes a made-up workflow file.
wf() { printf '%s\n' "$2" >"$W/$1.yml"; }
run() { "$G" "$W/$1.yml" >"$W/out" 2>&1; }
flagged() { grep -q "^::error title=Gradle cache in a private job::.*job $1 .*$2" "$W/out"; }

suite() {
    "$G" >"$W/out" 2>&1
    expect_rc "the repo's own workflows" $? 0

    wf private-default '
name: t
on: pull_request
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v7
      - uses: gradle/actions/setup-gradle@v6
      - run: ./scripts/download-sdk.sh 5.6.0'
    run private-default
    expect_rc "a private job with setup-gradle's default caching" $? 1
    check "...names the job and the step" 'flagged build "a Gradle action without cache-disabled: true"'

    wf private-disabled '
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: gradle/actions/setup-gradle@v6
        with:
          cache-disabled: true
      - run: ./scripts/download-sdk.sh 5.6.0'
    run private-disabled
    expect_rc "a private job with cache-disabled: true" $? 0

    wf private-quoted "
jobs:
  build:
    steps:
      - name: Gradle
        uses: 'gradle/actions/setup-gradle@v6'
        with:
          cache-disabled: 'true'   # quoted, with a comment
      - run: ./scripts/build-example.sh 5.6.0"
    run private-quoted
    expect_rc "a quoted 'true' and a quoted uses:" $? 0

    wf read-only '
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@v6
        with:
          cache-read-only: true
      - run: ./scripts/download-sdk.sh 5.6.0'
    run read-only
    expect_rc "cache-read-only: true alone (still restores)" $? 1

    wf disabled-false '
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@v6
        with:
          cache-disabled: false
      - run: ./scripts/download-sdk.sh 5.6.0'
    run disabled-false
    expect_rc "cache-disabled: false" $? 1

    wf commented-out '
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@v6
        with:
          # cache-disabled: true
          add-job-summary: never
      - run: ./scripts/download-sdk.sh 5.6.0'
    run commented-out
    expect_rc "a commented-out cache-disabled" $? 1

    wf other-step '
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@v6
      - uses: some/other-action@v1
        with:
          cache-disabled: true
      - run: ./scripts/download-sdk.sh 5.6.0'
    run other-step
    expect_rc "cache-disabled on another step does not count" $? 1

    wf token-only '
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@v6
      - run: gh release download x --repo someone/private
        env:
          GH_TOKEN: ${{ secrets.CI_SDK_TOKEN }}'
    run token-only
    expect_rc "a job that only uses CI_SDK_TOKEN" $? 1

    wf resources '
jobs:
  e2e:
    steps:
      - uses: gradle/actions/setup-gradle@v6
      - run: gh release download atak --repo rixau/tak-ci-resources'
    run resources
    expect_rc "a job that downloads from tak-ci-resources" $? 1

    wf wf-env '
env:
  GH_TOKEN: ${{ secrets.CI_SDK_TOKEN }}
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@v6
      - run: ./gradlew build'
    run wf-env
    expect_rc "a workflow-wide env with CI_SDK_TOKEN" $? 1

    wf paths-only "
on:
  pull_request:
    paths: ['scripts/download-sdk.sh']
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@v6
      - run: ./gradlew test"
    run paths-only
    expect_rc "a paths filter naming download-sdk.sh is not a private job" $? 0

    wf hash-in-string '
jobs:
  build:
    steps:
      - uses: gradle/actions/setup-gradle@v6
      - run: echo " #1" && ./scripts/download-sdk.sh 5.6.0'
    run hash-in-string
    expect_rc "a marker after \" #\" inside a string" $? 1

    wf public '
jobs:
  docs:
    steps:
      - uses: gradle/actions/setup-gradle@v6
      - run: ./gradlew javadoc'
    run public
    expect_rc "a job with no private files keeps its cache" $? 0

    wf mixed '
jobs:
  public:
    steps:
      - uses: gradle/actions/setup-gradle@v6
      - run: ./gradlew test
  private:
    steps:
      - uses: gradle/actions/setup-gradle@v6
      - run: ./scripts/download-sdk.sh 5.6.0
  publish:
    steps:
      - run: ./scripts/download-sdk.sh 5.6.0
      - run: cd lib && ./gradlew publish'
    run mixed
    expect_rc "three jobs, one of them bad" $? 1
    check "...flags only that one" 'flagged private "" && ! flagged public "" && ! flagged publish ""'

    wf legacy '
jobs:
  build:
    steps:
      - uses: gradle/gradle-build-action@v3
      - run: ./scripts/download-sdk.sh 5.6.0'
    run legacy
    expect_rc "the older gradle-build-action" $? 1

    for a in gradle/actions gradle/actions/dependency-submission; do
        wf other-entry "
jobs:
  build:
    steps:
      - uses: $a@v6
      - run: ./scripts/download-sdk.sh 5.6.0"
        run other-entry
        expect_rc "$a without cache-disabled" $? 1
    done

    wf wrapper-validation '
jobs:
  build:
    steps:
      - uses: gradle/actions/wrapper-validation@v6
      - run: ./scripts/download-sdk.sh 5.6.0'
    run wrapper-validation
    expect_rc "wrapper-validation (no cache) is not flagged" $? 0

    wf sdk-path '
jobs:
  build:
    steps:
      - uses: actions/download-artifact@v4
      - uses: gradle/actions/setup-gradle@v6
      - run: ./gradlew build -PatakSdkPath=sdks/5.6.0/main.jar'
    run sdk-path
    expect_rc "a job that builds with -PatakSdkPath from elsewhere" $? 1

    wf setup-java '
jobs:
  build:
    steps:
      - uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: 17
          cache: gradle
      - run: ./scripts/download-sdk.sh 5.6.0'
    run setup-java
    expect_rc "setup-java with cache: gradle" $? 1
    check "...says so" 'flagged build "setup-java with cache: gradle"'

    wf actions-cache '
jobs:
  build:
    steps:
      - uses: actions/cache@v4
        with:
          path: ~/.gradle/caches
          key: g
      - run: ./scripts/download-sdk.sh 5.6.0'
    run actions-cache
    expect_rc "actions/cache on ~/.gradle" $? 1

    wf cache-restore '
jobs:
  build:
    steps:
      - uses: actions/cache/restore@v4
        with:
          path: ~/.android/avd/*
          key: avd
      - run: ./scripts/download-sdk.sh 5.6.0'
    run cache-restore
    expect_rc "a restore-only, non-Gradle cache" $? 0

    "$G" "$W/private-default.yml" "$W/private-disabled.yml" >"$W/out" 2>&1
    expect_rc "several files, one bad" $? 1
    check "...names the bad file" 'grep -q "private-default.yml: job build" "$W/out" && ! grep -q "private-disabled.yml:" "$W/out"'

    "$G" "$W/nope.yml" >"$W/out" 2>&1
    expect_rc "a missing file" $? 64
}

ran=0
for a in mawk gawk "busybox awk"; do
    set -- $a
    command -v "$1" >/dev/null 2>&1 || continue
    [ "$1" != busybox ] || busybox awk 'BEGIN{}' >/dev/null 2>&1 || continue
    mkdir -p "$W/bin-$1"
    if [ "$#" = 2 ]; then
        printf '#!/bin/sh\nexec busybox awk "$@"\n' >"$W/bin-$1/awk"; chmod +x "$W/bin-$1/awk"
    else
        ln -sf "$(command -v "$1")" "$W/bin-$1/awk"
    fi
    echo "--- with $a"
    PATH="$W/bin-$1:$PATH" suite
    ran=1
done
[ "$ran" = 1 ] || { echo "--- with the default awk"; suite; }

echo
echo "$PASS passed, $FAILS failed"
[ "$FAILS" = 0 ]
