#!/usr/bin/env bash
# Checks that maven-central-mirror.init.gradle really redirects (#116): runs
# Gradle with it on a throwaway project that declares mavenCentral() everywhere
# our builds do, and compares the repositories Gradle ends up with. Resolves no
# dependencies, so it needs no network beyond the Gradle distribution.
#
#   scripts/check-maven-mirror.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
W="$(mktemp -d)"
trap 'rm -rf "$W"' EXIT

cat >"$W/settings.gradle" <<'GRADLE'
pluginManagement { repositories { google(); mavenCentral() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = 'mirror-check'
def show = { what, repos -> println "REPOS ${what} ${repos*.url.join(' ')}" }
show('pluginManagement', pluginManagement.repositories)
show('dependencyResolutionManagement', dependencyResolutionManagement.repositories)
gradle.projectsEvaluated {
    show('buildscript', gradle.rootProject.buildscript.repositories)
    show('project', gradle.rootProject.repositories)
}
GRADLE
cat >"$W/build.gradle" <<'GRADLE'
buildscript { repositories { google(); mavenCentral() } }
repositories { google(); mavenCentral() }
GRADLE

"$ROOT/lib/gradlew" --no-daemon -q -p "$W" \
    --init-script "$ROOT/scripts/maven-central-mirror.init.gradle" help >"$W/out" \
    || { cat "$W/out"; echo "::error::Gradle failed with maven-central-mirror.init.gradle"; exit 1; }

want="https://dl.google.com/dl/android/maven2/ https://maven-central.storage-download.googleapis.com/maven2/ https://repo.maven.apache.org/maven2/"
rc=0
for what in pluginManagement dependencyResolutionManagement buildscript project; do
    got="$(sed -n "s/^REPOS ${what} //p" "$W/out")"
    if [ "$got" = "$want" ]; then
        echo "ok   ${what}: mirror, then Maven Central"
    else
        echo "::error::maven-central-mirror.init.gradle does not redirect ${what} repositories: got '${got}', wanted '${want}'"
        rc=1
    fi
done
exit "$rc"
