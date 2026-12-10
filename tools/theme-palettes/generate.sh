#!/usr/bin/env bash
# Writes the theme colors and overlays into app/src/main/res from the seeds in Palettes.java.
# It uses the Material library Gradle already downloaded, so build the app once first.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
version="$(sed -n 's/^material = "\(.*\)"/\1/p' "$root/gradle/libs.versions.toml")"
aar="$(find "$HOME/.gradle/caches/modules-2" -name "material-$version.aar" | head -n 1)"
if [[ -z "$aar" ]]; then
    echo "Material $version is not in the Gradle cache. Build the app once, then try again." >&2
    exit 1
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
unzip -q -o "$aar" classes.jar -d "$work"
javac -nowarn -cp "$work/classes.jar" -d "$work" "$here/Palettes.java" 2>&1 | grep -v '^Note:' || true
java -cp "$work:$work/classes.jar" Palettes "$root/app/src/main/res"
echo "Wrote the theme palettes into app/src/main/res"
