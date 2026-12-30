#!/usr/bin/env bash
# Checks that a freshly scaffolded project builds (#132): packs the CLI and SDK
# from this checkout, runs the packed CLI's `init` on a throwaway plugin outside
# the repo, installs the packed packages there and runs the project's own
# `npm run build`. Needs `npm ci` in cli/ and sdk/ first, and network access to
# npm, but no Android SDK, no ATAK files and no secrets.
#
#   scripts/check-scaffold-build.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
W="$(mktemp -d)"
trap 'rm -rf "$W"' EXIT

mkdir -p "$W/plugin/app" "$W/bin"
for pkg in cli sdk; do
    (cd "$ROOT/$pkg" && npm run build && npm pack --pack-destination "$W")
    mv "$W"/atak-reactive-"$pkg"-*.tgz "$W/$pkg.tgz"
done
tar -xzf "$W/cli.tgz" -C "$W" # to $W/package

echo "include ':app'" >"$W/plugin/settings.gradle"
printf 'android {\n    buildTypes {\n        debug {\n        }\n    }\n}\n' >"$W/plugin/app/build.gradle"

# init runs `npm install`, which would fetch the SDK from npm: the wrong code,
# or a version not published yet. Skip it and install the packed one below.
printf '#!/bin/sh\nexit 0\n' >"$W/bin/npm"
chmod +x "$W/bin/npm"
(cd "$W/plugin" && ATAK_REACTIVE_NO_UPDATE_CHECK=1 PATH="$W/bin:$PATH" node "$W/package/dist/index.cjs" init)

cd "$W/plugin/web"
# The next step replaces these two entries, so check what a user would get first.
check_dep() { # <section> <package>
    local want got
    want="^$(tar -xzOf "$W/$2.tgz" package/package.json | node -p 'JSON.parse(fs.readFileSync(0, "utf8")).version')"
    got="$(node -p 'JSON.parse(fs.readFileSync("package.json", "utf8"))[process.argv[1]]?.[process.argv[2]]' "$1" "@atak-reactive/$2")"
    [ "$got" = "$want" ] || { echo "::error::The scaffolded package.json has @atak-reactive/$2 '$got' in $1, expected '$want'"; exit 1; }
}
check_dep dependencies sdk
check_dep devDependencies cli
npm pkg set "dependencies[@atak-reactive/sdk]=file:$W/sdk.tgz" "devDependencies[@atak-reactive/cli]=file:$W/cli.tgz"
npm install --no-audit --no-fund
npm run build || { echo "::error::A freshly scaffolded project fails npm run build"; exit 1; }
[ -f dist-assets/web/index.html ] || { echo "::error::The scaffolded build produced no dist-assets/web/index.html"; exit 1; }
echo "OK: a freshly scaffolded project builds"
