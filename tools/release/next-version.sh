#!/usr/bin/env bash
# Gives the apps the version of the next release: the last released one (released.txt) plus 1. Every build runs this,
# so nobody raises a version by hand, and a release can hand out a build that's already there.
# Prints the version. With --set it also writes it into the apps' files, for this build only.
set -euo pipefail
cd "$(dirname "$0")/../.."
last=$(tr -d '[:space:]' < tools/release/released.txt)
[[ "$last" =~ ^([0-9]+\.[0-9]+)\.([0-9]+)$ ]] || { echo "released.txt should hold a version such as 3.0.11, not '$last'." >&2; exit 1; }
export NEXT="${BASH_REMATCH[1]}.$((10#${BASH_REMATCH[2]} + 1))"
put() { # put <file> <what comes before the version>: also works on GitHub's Mac and Windows, unlike sed -i
  WHERE="$2" perl -0pi -e 's/($ENV{WHERE})"[^"]*"/$1"$ENV{NEXT}"/ or die "No version found in $ARGV\n"' "$1"
}
if [ "${1:-}" = --set ]; then
  put app/build.gradle.kts 'versionName = '
  put ios/project.yml 'MARKETING_VERSION: '
  put desktop-rs/Cargo.toml '(?m:^)version = '
  put desktop-rs/Cargo.lock 'name = "linked-player"\r?\nversion = '
fi
echo "$NEXT"
