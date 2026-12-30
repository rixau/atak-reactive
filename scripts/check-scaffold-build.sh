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
npm pkg set "dependencies[@atak-reactive/sdk]=file:$W/sdk.tgz" "devDependencies[@atak-reactive/cli]=file:$W/cli.tgz"
npm install --no-audit --no-fund
npm run build || { echo "::error::A freshly scaffolded project fails npm run build"; exit 1; }
[ -f dist-assets/web/index.html ] || { echo "::error::The scaffolded build produced no dist-assets/web/index.html"; exit 1; }
echo "OK: a freshly scaffolded project builds"
