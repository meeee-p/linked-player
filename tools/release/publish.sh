#!/usr/bin/env bash
# Publishes the version in released.txt with the files that were already built on a branch. It never builds anything.
# Only the apps that changed since the last release get the new version. The others are taken over from it, with the
# version they have. A build fits when the apps that changed are the same in it as here, and it has this version.
# Runs on GitHub (see .github/workflows/release.yml). Needs GITHUB_REPOSITORY, GITHUB_SHA, GH_TOKEN and the whole git history.
set -euo pipefail
cd "$(dirname "$0")/../.."
stop() { echo "::error::$1"; exit 1; }

version=$(tr -d '[:space:]' < tools/release/released.txt)
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || stop "released.txt should hold a version such as 3.0.12, not '$version'."
last=$(git tag --list 'build-*' | sed 's/^build-//' | sort -n | tail -n 1)
[ -n "$last" ] || stop "There's no earlier release to go by."
# Releases before 3.0.12 had no released.txt yet. Their highest version is in the apps' own files.
was=$(git show "build-$last:tools/release/released.txt" 2>/dev/null || {
  git show "build-$last:app/build.gradle.kts" | sed -n 's/.*versionName = "\(.*\)".*/\1/p'
  git show "build-$last:ios/project.yml" | sed -n 's/.*MARKETING_VERSION: "\(.*\)".*/\1/p'
  git show "build-$last:desktop-rs/Cargo.toml" | sed -n 's/^version = "\(.*\)".*/\1/p'
} | sort -V | tail -n 1)
if [ "$version" = "$(tr -d '[:space:]' <<< "$was")" ]; then
  echo "Version $version is already out, so there's nothing to release."
  exit 0
fi
changed=$(tools/release/changed-apps.sh "build-$last" "$GITHUB_SHA")
[ -n "$changed" ] || stop "No app has changed since build $last, so there's nothing to release. Put the last released version back in released.txt."
echo "Changed since build $last: "$changed

file_of() { case $1 in phone) echo LinkedPlayer.apk ;; ios) echo LinkedPlayer.ipa ;; windows) echo LinkedPlayer-Rust-Preview.msi ;; esac; }
artifact_of() { case $1 in phone) echo android-release ;; ios) echo ios-release ;; windows) echo windows-rs-release ;; esac; }
name_of() { case $1 in phone) echo "Android phone" ;; ios) echo iPhone ;; windows) echo Windows ;; esac; }

# The newest build that fits. The ones of only the playing test or the pictures count as finished too, but have no files.
builds=$(gh api "repos/$GITHUB_REPOSITORY/actions/workflows/build-apk.yml/runs?event=workflow_dispatch&status=success&per_page=100" \
  --jq '.workflow_runs | sort_by(-.run_number) | .[] | "\(.id) \(.run_number) \(.head_sha)"')
found=
while read -r run number sha; do
  # Phones refuse an update with a lower build number than the one they have.
  [ -n "$run" ] && [ "$number" -gt "$last" ] || continue
  git cat-file -e "$sha^{commit}" 2>/dev/null || continue
  differs=$(tools/release/changed-apps.sh "$sha" "$GITHUB_SHA")
  fits=yes; for app in $changed; do ! grep -qx "$app" <<< "$differs" || fits=; done
  [ -n "$fits" ] || continue
  rm -rf out; mkdir out
  for name in version $(for app in $changed; do artifact_of "$app"; done); do
    gh run download "$run" -R "$GITHUB_REPOSITORY" -n "$name" -D out || { echo "Build $number has no $name, or it's gone."; fits=; break; }
  done
  [ -n "$fits" ] || continue
  if [ "$(tr -d '[:space:]' < out/version.txt)" = "$version" ]; then found=$number; break; fi
  echo "Build $number has the same apps, but says version $(cat out/version.txt)."
done <<< "$builds"
[ -n "$found" ] || stop "No finished build has exactly these apps as version $version. Put the last released version back in released.txt, build that on a branch, then release again."

# The apps that didn't change come from the last release, with their version and build number from its table.
before=$(gh release view "build-$last" -R "$GITHUB_REPOSITORY" --json body --jq .body)
table=; kept=
for app in phone ios windows; do
  if grep -qx "$app" <<< "$changed"; then
    table+="| $(name_of $app) | $version | $found (new) |"$'\n'
  else
    row=$(sed -n "s/^| $(name_of $app) | \([^|]*\) | \([0-9]*\).*/\1 \2/p" <<< "$before" | head -n 1)
    [ -n "$row" ] || stop "The last release doesn't say which version of $(name_of $app) it has."
    gh release download "build-$last" -R "$GITHUB_REPOSITORY" -p "$(file_of $app)" -D out
    table+="| $(name_of $app) | ${row% *} | ${row#* } |"$'\n'
    kept+="- $(file_of $app) is unchanged, from build-${row#* }."$'\n'
  fi
  [ -s "out/$(file_of $app)" ] || stop "$(file_of $app) is missing."
done
{
  echo "Download **LinkedPlayer.apk** below on your phone to install or update."
  echo "**LinkedPlayer.ipa** is the iPhone app (install it with SideStore; see docs/IOS_SETUP.md)."
  echo "**LinkedPlayer-Rust-Preview.msi** is the Windows app (run it to install or update; see docs/WINDOWS_SETUP.md)."
  echo
  echo "### Latest versions"
  echo "Check each device's About screen against this: version and build should match."
  echo
  echo "| App | Version | Build |"
  echo "|---|---|---|"
  echo "$table"
  echo "### What's new"
  # The commit that only starts the release isn't news.
  git log --no-merges --invert-grep --grep='^Release [0-9]' --format='- %s' "build-$last..HEAD"
  echo; echo "Built from $sha."
  if [ -n "$kept" ]; then echo; echo "### Not rebuilt (no changes)"; printf '%s' "$kept"; fi
  echo
  echo "### No longer updated"
  old="[build-85](https://github.com/$GITHUB_REPOSITORY/releases/tag/build-85)"
  echo "- LinkedPlayer-Watch.apk (the Wear OS watch app) is in $old."
  echo "- LinkedPlayer-Windows.msi (the Kotlin Windows app) is in $old."
} > out/notes.md
cat out/notes.md

gh release create "build-$found" out/LinkedPlayer.apk out/LinkedPlayer.ipa out/LinkedPlayer-Rust-Preview.msi -R "$GITHUB_REPOSITORY" \
  --target "$GITHUB_SHA" --title "Linked Player $version (build $found)" --notes-file out/notes.md --latest
