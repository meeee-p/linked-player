#!/bin/bash
# Runs the Windows app (desktop-rs) on a virtual screen in the cloud container, with a made-up
# library and its own data folder (never real data), so a change can be clicked through and
# screenshotted. Linux stand-ins: Xvfb for the screen, the software renderer, libmpv2.
#
#   windows-app.sh start [--release]   build if needed, make the library, open the app (1400×900)
#   windows-app.sh click X Y [WAIT]    left-click at X,Y (pixels from the top left), then wait (s)
#   windows-app.sh right X Y [WAIT]    right-click
#   windows-app.sh type "TEXT"         type into whatever has focus
#   windows-app.sh key KEYS            e.g. Return, Escape, ctrl+a
#   windows-app.sh shot NAME           screenshot → $LP_SHOTS/NAME.png (prints the path)
#   windows-app.sh mem                 memory now, and CPU over 10 s
#   windows-app.sh log                 the last lines the app printed
#   windows-app.sh stop
#
# LP_SHOTS: where screenshots go (default: $STATE/shots). Each start begins with fresh app data
# (settings: the fake library, dark theme); set LP_KEEP=1 to keep the data from the last run.
# LP_THEME=Light starts it light; LP_SOLID=1 as if Windows' "Transparency effects" were off.
# LP_APP=path runs an app built earlier (still called linked-player) instead, for before/after
# shots; with another LP_STATE and LP_DISPLAY (default :77) two can run side by side.
set -eu
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
STATE=${LP_STATE:-${TMPDIR:-/tmp}/lp-windows-app}
SHOTS=${LP_SHOTS:-$STATE/shots}
LIB=${XDG_CACHE_HOME:-$HOME/.cache}/linked-player-check/fake-library
export DISPLAY=${LP_DISPLAY:-:77}
mkdir -p "$STATE" "$SHOTS"

need() {
  local missing=()
  for pair in Xvfb:xvfb xdotool:xdotool import:imagemagick xwininfo:x11-utils ffmpeg:ffmpeg; do
    command -v "${pair%%:*}" >/dev/null || missing+=("${pair#*:}")
  done
  ldconfig -p | grep -q libmpv.so.2 || missing+=(libmpv2)
  ldconfig -p | grep -q libxkbcommon-x11 || missing+=(libxkbcommon-x11-0)
  if [ ${#missing[@]} -gt 0 ]; then
    echo "Installing ${missing[*]}…"
    (apt-get update -qq && apt-get install -y -qq "${missing[@]}") >/dev/null
  fi
}

window() { xwininfo -root -tree 2>/dev/null | grep '"linked-player"' | head -1 | awk '{print $1}'; }

case "${1:-}" in
  start)
    need
    profile=debug; [ "${2:-}" = "--release" ] && profile=release
    export PATH=$HOME/.cargo/bin:$PATH
    app=${LP_APP:-$ROOT/desktop-rs/target/$profile/linked-player}
    [ -n "${LP_APP:-}" ] || (cd "$ROOT/desktop-rs" && cargo build --quiet $([ $profile = release ] && echo --release))
    python3 "$ROOT/tools/dev/fake-library.py" "$LIB"
    "$0" stop >/dev/null 2>&1 || true
    if [ -z "${LP_KEEP:-}" ]; then
      rm -rf "$STATE/appdata" "$STATE/local"
      mkdir -p "$STATE/appdata/Linked Player"
      printf '{"musicFolders":"%s","theme":"%s","showUpNext":true}\n' "$LIB" "${LP_THEME:-Dark}" > "$STATE/appdata/Linked Player/settings.json"
    fi
    Xvfb "$DISPLAY" -screen 0 1400x900x24 >/dev/null 2>&1 & echo $! > "$STATE/xvfb.pid"
    for _ in $(seq 50); do xwininfo -root >/dev/null 2>&1 && break; sleep 0.2; done
    APPDATA=$STATE/appdata LOCALAPPDATA=$STATE/local SLINT_BACKEND=winit-software RUST_BACKTRACE=1 \
      "$app" > "$STATE/app.log" 2>&1 & echo $! > "$STATE/app.pid"
    for _ in $(seq 30); do [ -n "$(window)" ] && break; sleep 0.5; done
    [ -n "$(window)" ] || { echo "The app didn't open:"; tail -20 "$STATE/app.log"; exit 1; }
    sleep 3 # the library scan and first draw
    xdotool windowfocus "$(window)" 2>/dev/null || true
    echo "Running $app. Library: $LIB"
    ;;
  click|right)
    btn=1; [ "$1" = right ] && btn=3
    xdotool mousemove "$2" "$3"; sleep 0.2; xdotool click $btn; sleep "${4:-1}"
    ;;
  type) xdotool type --delay 30 "$2"; sleep 0.5 ;;
  key) xdotool key "$2"; sleep 0.7 ;;
  shot)
    # Just the app's window (menus and dialogs are drawn inside it); the whole screen if it's gone.
    w=$(window); import -window "${w:-root}" "$SHOTS/$2.png"; echo "$SHOTS/$2.png"
    ;;
  mem)
    pid=$(cat "$STATE/app.pid")
    grep -E 'VmRSS|RssAnon' "/proc/$pid/status" | tr -s ' '
    t1=$(awk '{print $14+$15}' "/proc/$pid/stat"); sleep 10; t2=$(awk '{print $14+$15}' "/proc/$pid/stat")
    echo "CPU over 10 s: $(( (t2 - t1) * 100 / $(getconf CLK_TCK) / 10 ))% of one core"
    ;;
  log) tail -n "${2:-30}" "$STATE/app.log" ;;
  stop)
    for f in app xvfb; do [ -f "$STATE/$f.pid" ] && kill "$(cat "$STATE/$f.pid")" 2>/dev/null || true; rm -f "$STATE/$f.pid"; done
    echo "Stopped."
    ;;
  *) sed -n '2,20p' "$0"; exit 1 ;;
esac
