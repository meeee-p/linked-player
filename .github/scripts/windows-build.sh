#!/bin/bash
# Tests the Windows app and makes its release exe (on the Windows runner, from desktop-rs/).
#   windows-build.sh        the tests and target/release/linked-player.exe
#   windows-build.sh tidy   leaves only the compiled libraries in target/, for the cache
#                           (.github/actions/rust-cache): every build makes the app's own files again
set -uo pipefail
if [ "${1:-}" = tidy ]; then
  cargo clean -p linked-player -p linked-player-screens
  cargo clean --release -p linked-player -p linked-player-screens
  exit
fi
export CARGO_INCREMENTAL=0 # only helps when the same folder is built again
# The two use different build settings and share nothing, so they run side by side.
cargo test > test.log 2>&1 &
tests=$!
cargo build --release
build=$?
wait $tests
ok=$?
echo "::group::Tests"; cat test.log; echo "::endgroup::"
grep -E '^test result|FAILED|panicked|^error' test.log
rm test.log
[ $build -eq 0 ] && [ $ok -eq 0 ]
