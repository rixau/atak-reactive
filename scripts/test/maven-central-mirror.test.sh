#!/usr/bin/env bash
# Checks that every ./gradlew call in the workflows, and the one in
# build-example.sh, passes maven-central-mirror.init.gradle, so no CI build goes
# back to fetching everything from Maven Central (#116). Static: runs no Gradle;
# scripts/check-maven-mirror.sh checks that the init script works.
#
# One exemption: publishAndReleaseToMavenCentral must NOT use the mirror. Its job
# holds the signing key and the Sonatype login, and the mirror is unofficial.
#
#   scripts/test/maven-central-mirror.test.sh
set -uo pipefail
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
FAILS=0

[ -f "$REPO_DIR/scripts/maven-central-mirror.init.gradle" ] \
    || { echo "FAIL scripts/maven-central-mirror.init.gradle is missing"; FAILS=1; }

calls=0
shopt -s nullglob
for f in "$REPO_DIR"/.github/workflows/*.yml "$REPO_DIR"/.github/workflows/*.yaml "$REPO_DIR/scripts/build-example.sh"; do
    # Comments dropped, then backslash continuations joined, so that each
    # command is one line.
    while IFS= read -r cmd; do
        calls=$((calls + 1))
        task=$(printf '%s\n' "$cmd" | grep -oE ':bridge:[A-Za-z]+|assemble[A-Za-z]+' | head -1)
        case "$cmd" in
            *publishAndReleaseToMavenCentral*maven-central-mirror*)
                echo "FAIL ${f#"$REPO_DIR"/}: the publish job must not use the mirror"; FAILS=$((FAILS + 1)) ;;
            *publishAndReleaseToMavenCentral*) echo "ok   ${f#"$REPO_DIR"/} ($task): exempt, holds signing secrets" ;;
            *--init-script*scripts/maven-central-mirror.init.gradle*) echo "ok   ${f#"$REPO_DIR"/} ($task)" ;;
            *) echo "FAIL ${f#"$REPO_DIR"/}: no --init-script for the mirror: $cmd"; FAILS=$((FAILS + 1)) ;;
        esac
    done < <(grep -vE '^[[:space:]]*#' "$f" | sed -e ':a' -e '/\\$/{N;s/\\\n */ /;ba' -e '}' | grep -F './gradlew ')
done
[ "$calls" -ge 4 ] || { echo "FAIL found $calls ./gradlew calls, expected at least 4"; FAILS=$((FAILS + 1)); }

echo
echo "$calls calls checked, $FAILS failed"
[ "$FAILS" = 0 ]
