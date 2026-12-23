#!/bin/bash
# Checks what can be checked without a phone, a Mac or Google's Maven (which the cloud
# container can't reach), in a few minutes, before anything goes to GitHub:
#   kotlin  the shared :core tests (core/src/jvmTest), compiled with the stand-alone Kotlin compiler
#   rust    the Windows app's tests (cargo test in desktop-rs)
#   syntax  a syntax pass over the Android app, :shared and :core (unresolved names are expected
#           without the Android SDK; only real syntax mistakes are reported)
# Usage: tools/dev/check.sh [kotlin] [rust] [syntax]   (none = all three, run side by side)
# Exit code 0 = everything passed. The iPhone app (Swift) can only be checked by CI's Mac build.
set -u
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
CACHE=${XDG_CACHE_HOME:-$HOME/.cache}/linked-player-check
JARS=$CACHE/jars
mkdir -p "$JARS"
WANT=${*:-kotlin rust syntax}
want() { [[ " $WANT " == *" $1 "* ]]; }

# The compiler and libraries, pinned. Kotlin 2.0.21 is what Gradle 8.14's own copy is; it reads
# the project's code fine (the project builds with 2.4 on CI).
KV=2.0.21
MAVEN=https://repo1.maven.org/maven2
LIBS=(
  "org/jetbrains/kotlin/kotlin-compiler-embeddable/$KV/kotlin-compiler-embeddable-$KV.jar"
  "org/jetbrains/kotlin/kotlin-stdlib/$KV/kotlin-stdlib-$KV.jar"
  "org/jetbrains/kotlin/kotlin-script-runtime/$KV/kotlin-script-runtime-$KV.jar"
  "org/jetbrains/kotlin/kotlin-reflect/$KV/kotlin-reflect-$KV.jar"
  "org/jetbrains/kotlin/kotlin-daemon-embeddable/$KV/kotlin-daemon-embeddable-$KV.jar"
  "org/jetbrains/kotlin/kotlin-serialization-compiler-plugin-embeddable/$KV/kotlin-serialization-compiler-plugin-embeddable-$KV.jar"
  "org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.8.0/kotlinx-coroutines-core-jvm-1.8.0.jar"
  "org/jetbrains/kotlinx/kotlinx-serialization-core-jvm/1.7.3/kotlinx-serialization-core-jvm-1.7.3.jar"
  "org/jetbrains/kotlinx/kotlinx-serialization-json-jvm/1.7.3/kotlinx-serialization-json-jvm-1.7.3.jar"
  "org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330.jar"
  "org/jetbrains/annotations/13.0/annotations-13.0.jar"
  "junit/junit/4.13.2/junit-4.13.2.jar"
  "org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar"
)
jar() { echo "$JARS/$(basename "$1")"; }
fetch_jars() {
  for p in "${LIBS[@]}"; do
    f=$(jar "$p"); [ -s "$f" ] && continue
    # Gradle's bundled copy, when the machine has one, saves the biggest download.
    local g; g=$(ls /opt/gradle-*/lib/"$(basename "$p")" 2>/dev/null | head -1)
    if [ -n "$g" ]; then cp "$g" "$f"; continue; fi
    curl -fsSL --retry 3 -o "$f.part" "$MAVEN/$p" && mv "$f.part" "$f" || { echo "Couldn't download $p"; return 1; }
  done
}
cp_of() { local out=""; for n in "$@"; do out+="$(ls "$JARS"/$n-*.jar | head -1):"; done; echo "${out%:}"; }
compiler() {
  java -Xmx3g -cp "$(cp_of kotlin-compiler-embeddable kotlin-stdlib kotlin-script-runtime kotlin-reflect kotlinx-coroutines-core-jvm trove4j kotlin-daemon-embeddable annotations)" \
    org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect "$@"
}

WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
FAILED=()

run_kotlin() {
  local src=$ROOT/core/src out=$WORK/kt
  local cp; cp=$(cp_of kotlin-stdlib kotlinx-serialization-core-jvm kotlinx-serialization-json-jvm junit hamcrest-core)
  mkdir -p "$out"
  compiler -Xmulti-platform -Xplugin="$(cp_of kotlin-serialization-compiler-plugin-embeddable)" -cp "$cp" -d "$out" \
    $(find "$src/commonMain" "$src/jvmMain" "$src/jvmTest" -name '*.kt') \
    "$ROOT/app/src/main/java/com/linkedplayer/app/GlassColors.kt" "$ROOT/app/src/test/java/com/linkedplayer/app/GlassColorsTest.kt" \
    > "$WORK/kt-compile.txt" 2>&1
  if grep -q '^error:\|: error:' "$WORK/kt-compile.txt" || [ ! -d "$out/com" ]; then
    grep -E 'error' "$WORK/kt-compile.txt" | head -30; return 1
  fi
  local classes; classes=$(cd "$src/jvmTest/kotlin" && find . -name '*Test.kt' | sed 's#^\./##; s#\.kt$##; s#/#.#g')
  classes+=" com.linkedplayer.app.GlassColorsTest" # the phone app's glass colors: plain math, no Android needed
  java -cp "$out:$cp" org.junit.runner.JUnitCore $classes > "$WORK/kt-run.txt" 2>&1
  local ok=$?
  grep -E '^OK|^Tests run|^[0-9]+\) |expected|at com\.linkedplayer' "$WORK/kt-run.txt" | head -40
  return $ok
}

run_rust() {
  command -v cargo >/dev/null || [ -x "$HOME/.cargo/bin/cargo" ] || {
    echo "Installing Rust (rustup)…"
    curl -fsSL https://sh.rustup.rs | sh -s -- -y --profile minimal >/dev/null 2>&1 || { echo "Couldn't install Rust"; return 1; }
  }
  export PATH=$HOME/.cargo/bin:$PATH
  (cd "$ROOT/desktop-rs" && cargo test --quiet 2>&1) > "$WORK/rs.txt"
  local ok=$?
  grep -E '^test result|FAILED|panicked|^error|^failures' "$WORK/rs.txt" | head -40
  [ $ok -ne 0 ] && grep -B2 -A12 '^error' "$WORK/rs.txt" | head -60
  return $ok
}

run_syntax() {
  local files; files=$(find "$ROOT/app/src/main" "$ROOT/shared/src/main" "$ROOT/core/src/commonMain" "$ROOT/core/src/jvmMain" -name '*.kt')
  compiler -Xmulti-platform -cp "$(cp_of kotlin-stdlib)" -d "$WORK/syn" $files > "$WORK/syn.txt" 2>&1
  # Parse errors only: the Android SDK isn't here, so everything else (unresolved names) is noise.
  if grep -iE 'error: (syntax error|expecting|unexpected tokens|unclosed)' "$WORK/syn.txt" > "$WORK/syn-bad.txt"; then
    head -30 "$WORK/syn-bad.txt"; return 1
  fi
  echo "No syntax errors in $(echo "$files" | wc -l) Kotlin files."
}

if want kotlin || want syntax; then
  command -v java >/dev/null || { echo "Java is needed for the Kotlin checks."; exit 1; }
  fetch_jars || exit 1
fi

start=$SECONDS
pids=()
for job in kotlin rust syntax; do
  want $job || continue
  ( run_$job > "$WORK/$job.out" 2>&1; echo $? > "$WORK/$job.code" ) &
  pids+=($!)
done
wait "${pids[@]}"

for job in kotlin rust syntax; do
  want $job || continue
  code=$(cat "$WORK/$job.code")
  if [ "$code" = 0 ]; then echo "== $job: passed"; else echo "== $job: FAILED"; FAILED+=($job); fi
  sed 's/^/   /' "$WORK/$job.out"
done
echo "Took $((SECONDS - start)) s."
if [ ${#FAILED[@]} -gt 0 ]; then echo "Failed: ${FAILED[*]}"; exit 1; fi
echo "All passed."
