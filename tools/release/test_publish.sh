#!/usr/bin/env bash
# Tries the release scripts in a made-up project with a stand-in for GitHub. Ends with "Releases: all fine."
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
export GIT_CONFIG_GLOBAL=/dev/null GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t
export GITHUB_REPOSITORY=me/app GH_TOKEN=none STATE=$tmp/state PATH=$tmp/bin:$PATH

mkdir -p "$tmp/bin"
cat > "$tmp/bin/gh" <<'GH'
#!/usr/bin/env bash
case "$1 $2" in
  "api "*event=workflow_dispatch*status=success*) sort -rnk2 "$STATE/runs" ;;
  "run download") [ -d "$STATE/files/$3/$7" ] && cp "$STATE/files/$3/$7"/* "$9/" ;;
  "release view") cat "$STATE/notes-$3" ;;
  "release download") cp "$STATE/release-$3/$7" "$9/" ;;
  "release create") for f in "$4" "$5" "$6"; do [ -s "$f" ] || exit 1; done; mkdir "$STATE/release-$3"; cp "$4" "$5" "$6" "$STATE/release-$3/"; cp out/notes.md "$STATE/notes-$3"; echo "$3" > "$STATE/published" ;;
  *) echo "Unexpected: gh $*" >&2; exit 1 ;;
esac
GH
chmod +x "$tmp/bin/gh"

new() { # A project where build 5 is out: Windows went to 1.0.2 in it, the phones are still 1.0.1 from build 3.
  rm -rf "$tmp/app" "$STATE"; mkdir -p "$tmp/app/tools/release" "$tmp/app/app" "$tmp/app/ios" "$tmp/app/core" "$tmp/app/desktop-rs" "$STATE/files" "$STATE/release-build-5"
  cd "$tmp/app"; git init -q -b main
  cp "$here/publish.sh" "$here/next-version.sh" "$here/changed-apps.sh" tools/release/; echo out > .gitignore; echo hi > README.md
  printf '  versionName = "1.0.1"\n' > app/build.gradle.kts; printf '  MARKETING_VERSION: "1.0.1"\n' > ios/project.yml; echo one > core/a.kt
  printf 'version = "1.0.2"\nx = { version = "9" }\n' > desktop-rs/Cargo.toml; printf 'name = "a"\nversion = "7"\n\nname = "linked-player"\nversion = "1.0.2"\n' > desktop-rs/Cargo.lock
  [ "${1:-}" = before ] || echo 1.0.2 > tools/release/released.txt
  save Start; git tag build-5; : > "$STATE/runs"
  for f in apk ipa; do echo "old $f" > "$STATE/release-build-5/LinkedPlayer.$f"; done; echo "old msi" > "$STATE/release-build-5/LinkedPlayer-Rust-Preview.msi"
  printf '| Android phone | 1.0.1 | 3 |\n| iPhone | 1.0.1 | 3 |\n| Windows | 1.0.2 | 5 (new) |\n' > "$STATE/notes-build-5"
}
save() { git add -A; git commit -qm "$1"; }
change() { echo "$RANDOM $2" >> "$1/x"; save "$2"; }
built() { # built <number> <version> <apps…>
  local d="$STATE/files/9$1" n=$1 a; echo "9$n $n $(git rev-parse HEAD)" >> "$STATE/runs"; mkdir -p "$d/version"; echo "$2" > "$d/version/version.txt"; shift 2
  for a in "$@"; do case $a in
    phone) mkdir "$d/android-release"; echo "apk $n" > "$d/android-release/LinkedPlayer.apk" ;;
    ios) mkdir "$d/ios-release"; echo "ipa $n" > "$d/ios-release/LinkedPlayer.ipa" ;;
    windows) mkdir "$d/windows-rs-release"; echo "msi $n" > "$d/windows-rs-release/LinkedPlayer-Rust-Preview.msi" ;;
  esac; done
}
release() { echo "$1" > tools/release/released.txt; echo tested >> README.md; save "Release $1"; }
fail() { echo "FAILED: $1"; exit 1; }
expect() { # expect <what it's about> <tag, or "nothing"> <words it says…>
  local about=$1 want=$2 said got; shift 2
  said=$(GITHUB_SHA=$(git rev-parse HEAD) tools/release/publish.sh 2>&1) || true
  got=$(cat "$STATE/published" 2>/dev/null || echo nothing)
  [ "$got" = "$want" ] || { echo "$said"; fail "$about. Published: $got"; }
  for words in "$@"; do grep -qF -- "$words" <<< "$said" || { echo "$said"; fail "$about. It didn't say: $words"; }; done
}
has() { [ "$(cat "$STATE/release-$1/$2")" = "$3" ] || fail "$2 in $1 is '$(cat "$STATE/release-$1/$2")', not '$3'"; }

new; change app "A phone change"; built 8 1.0.3 phone
expect "a merge publishes nothing" nothing "already out"
release 1.0.3
expect "a release takes the build from before the merge, and keeps the apps that didn't change" build-8 "- A phone change" \
  "| Android phone | 1.0.3 | 8 (new) |" "| iPhone | 1.0.1 | 3 |" "| Windows | 1.0.2 | 5 |" "LinkedPlayer.ipa is unchanged, from build-3"
has build-8 LinkedPlayer.apk "apk 8"; has build-8 LinkedPlayer.ipa "old ipa"; has build-8 LinkedPlayer-Rust-Preview.msi "old msi"
! grep -q "Release 1.0.3" out/notes.md || fail "the release commit is listed as news"
git tag build-8
expect "the same release doesn't go out twice" build-8 "already out"
change core "Shared code"; built 9 1.0.4 phone ios; release 1.0.4
expect "shared code counts for both phones, and an app that's kept twice still says where it's from" build-9 \
  "| Android phone | 1.0.4 | 9 (new) |" "| iPhone | 1.0.4 | 9 (new) |" "| Windows | 1.0.2 | 5 |"
has build-9 LinkedPlayer-Rust-Preview.msi "old msi"

new before; echo 1.0.2 > tools/release/released.txt; save "Merging and releasing are separate now"
expect "a release from before there was a released.txt counts by its highest version" nothing "already out"

new; change desktop-rs "Windows"; built 8 1.0.3 windows; echo x > NOTES.md; save "Notes"; echo "99 9 $(git rev-parse HEAD)" >> "$STATE/runs"; release 1.0.3
expect "notes after the build don't matter, nor a run without files" build-8 "| Windows | 1.0.3 | 8 (new) |" "Build 9 has no version"

new; change app "One"; built 8 1.0.3 phone; change app "Two"; release 1.0.3
expect "an app change that wasn't built stops it" nothing "No finished build has exactly these apps"

new; change app "One"; built 8 1.0.3 phone; change ios "Two"; release 1.0.3
expect "two changes that were never built together stop it" nothing "No finished build has exactly these apps"

new; change app "One"; change ios "Two"; built 8 1.0.3 phone; release 1.0.3
expect "a build without one of the apps isn't used" nothing "Build 8 has no ios-release"

new; change app "One"; built 8 1.0.3 phone; release 1.0.4
expect "a build with another version isn't used" nothing "says version 1.0.3"

new; change app "One"; built 4 1.0.3 phone; release 1.0.3
expect "a build older than the last release isn't used" nothing "No finished build"

new; change app "One"; built 8 1.0.3 phone; built 10 1.0.3 phone; release 1.0.3
expect "the newest build wins" build-10 "| 10 (new) |"

new; release 1.0.3
expect "nothing changed, so nothing to release" nothing "No app has changed"

new; release "next week"
expect "a strange version stops it" nothing "should hold a version"

new; echo 1.0.9 > tools/release/released.txt; [ "$(tools/release/next-version.sh)" = 1.0.10 ] || fail "after 1.0.9 comes $(tools/release/next-version.sh)"
[ -z "$(git diff --name-only -- app ios desktop-rs)" ] || fail "asking for the version changed the apps' files"
tools/release/next-version.sh --set > /dev/null
[ "$(cat app/build.gradle.kts ios/project.yml desktop-rs/*)" = '  versionName = "1.0.10"
  MARKETING_VERSION: "1.0.10"
name = "a"
version = "7"

name = "linked-player"
version = "1.0.10"
version = "1.0.10"
x = { version = "9" }' ] || { cat app/build.gradle.kts ios/project.yml desktop-rs/*; fail "the version isn't in the right places"; }
echo "Releases: all fine."
