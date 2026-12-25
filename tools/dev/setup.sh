#!/usr/bin/env bash
# Gets a fresh Linux machine ready for check.sh and phone-tour.py. Safe to run again.
# windows-app.sh installs what it needs by itself.
# The iPhone app can't be built on Linux. check.sh fetches the Swift compiler itself when you ask it for iphone (1 GB).
set -euo pipefail
cd "$(dirname "$0")/../.."
SDK="${ANDROID_HOME:-/opt/android-sdk}"
SITE=https://dl.google.com/android/repository
java=$(java -version 2>&1 | sed -n 's/.* version "\([0-9]*\).*/\1/p' || true)
[ "${java:-0}" -ge 17 ] || { echo "This needs Java 17 or newer, and this machine has ${java:-none}. Install it first."; exit 1; }
root=; [ "$(id -u)" = 0 ] || root=sudo

export PATH="$HOME/.cargo/bin:$PATH"
if ! command -v cargo >/dev/null; then
  tmp=$(mktemp -d)
  curl -sSfo "$tmp/rustup-init" "https://static.rust-lang.org/rustup/dist/$(uname -m)-unknown-linux-gnu/rustup-init"
  chmod +x "$tmp/rustup-init"; "$tmp/rustup-init" -y --profile minimal >/dev/null 2>&1
  rm -r "$tmp"
fi
rustup target add x86_64-pc-windows-gnu >/dev/null 2>&1

# The small Windows compiler for check.sh, and ffmpeg, which makes the made-up library.
want=()
for pair in x86_64-w64-mingw32-gcc:gcc-mingw-w64-x86-64-posix ffmpeg:ffmpeg; do
  command -v "${pair%%:*}" >/dev/null || want+=("${pair#*:}")
done
# The shared code is compiled with Java 17 exactly (jvmToolchain in core/build.gradle.kts). It can sit beside a newer one.
ls /usr/lib/jvm/*17*/bin/javac >/dev/null 2>&1 || [ "$java" = 17 ] || want+=(openjdk-17-jdk-headless)
if [ ${#want[@]} -gt 0 ]; then
  $root apt-get update -qq || true # another list that can't be reached doesn't matter
  $root apt-get install -y -qq --no-install-recommends "${want[@]}" >/dev/null
fi

if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  tmp=$(mktemp -d)
  zip=$(curl -sSf "$SITE/repository2-3.xml" | grep -oE 'commandlinetools-linux-[0-9]+_latest.zip' | sort -t- -k3 -n | tail -n 1)
  curl -sSfo "$tmp/tools.zip" "$SITE/$zip"
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mkdir -p "$SDK/cmdline-tools"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -r "$tmp"
fi
# The same Android version as compileSdk in app/build.gradle.kts.
yes 2>/dev/null | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null 2>&1 || true
"$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" "platforms;android-37.1" "build-tools;36.0.0" "platform-tools" >/dev/null
grep -qs '^sdk.dir=' local.properties || echo "sdk.dir=$SDK" >> local.properties # the Last.fm keys may be in there too

# Maven Central now and then refuses shared cloud addresses, also after a first try that worked. Google hosts a
# mirror of it, used in a Claude cloud session and wherever that first try fails.
central=$(curl -s -o /dev/null -w '%{http_code}' https://repo1.maven.org/maven2/junit/junit/4.13.2/junit-4.13.2.pom || true)
if [ "${CLAUDE_CODE_REMOTE:-}" = true ] || [ "$central" != 200 ]; then
  mkdir -p ~/.gradle/init.d
  cat > ~/.gradle/init.d/mirror.gradle.kts <<'KTS'
val mirror = "https://maven-central.storage-download.googleapis.com/maven2/"
fun RepositoryHandler.useMirror() = withType<MavenArtifactRepository>().configureEach {
    if (url.host == "repo.maven.apache.org" || url.host == "repo1.maven.org") setUrl(mirror)
}
settingsEvaluated { pluginManagement.repositories.useMirror(); dependencyResolutionManagement.repositories.useMirror() }
KTS
fi
echo "Ready."
