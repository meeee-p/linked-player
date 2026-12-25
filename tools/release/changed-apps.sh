#!/usr/bin/env bash
# Which apps differ between two commits: prints phone, ios and windows, one per line, or nothing.
#   changed-apps.sh FROM [TO]     TO is HEAD unless you say otherwise
# The builds and the releases both go by this, so what's built is what a release needs.
set -euo pipefail
cd "$(dirname "$0")/../.."
if ! git cat-file -e "${1:-none}^{commit}" 2>/dev/null; then printf 'phone\nios\nwindows\n'; exit 0; fi # unknown: all, to be safe
files=$(git diff --name-only --no-renames "$1" "${2:-HEAD}")
# What every app is built with, then what the two Kotlin apps share. The Windows app uses none of the Kotlin code.
all='\.github/workflows/build-apk\.yml|\.github/actions/|\.github/scripts/|tools/release/next-version\.sh'
kotlin='core/|gradle/|build\.gradle\.kts|settings\.gradle\.kts|gradle\.properties|gradlew'
has() { grep -qE "^($1)" <<< "$files"; }
if has "$all|$kotlin|app/|shared/"; then echo phone; fi
if has "$all|$kotlin|ios/"; then echo ios; fi
if has "$all|desktop-rs/"; then echo windows; fi
