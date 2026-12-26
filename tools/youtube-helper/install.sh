#!/usr/bin/env bash
# Puts Linked Player's YouTube helper on the server (Arch Linux), updates it, or takes it off again.
#   sudo ./install.sh          install (safe to run again)
#   sudo ./install.sh update   get the newest yt-dlp, when songs stop playing
#   sudo ./install.sh remove   take everything off
# It opens nothing: the helper only listens on the server itself. README.md says what comes after.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
APP=/opt/linked-player-youtube
SETTINGS=/etc/linked-player-youtube.env
UNIT=linked-player-youtube.service

[ "$(id -u)" = 0 ] || { echo "Run it with sudo: sudo $0 ${1:-}"; exit 1; }

# yt-dlp and ytmusicapi in a folder of their own, so they can be newer than Arch's. The new copy is
# made beside the old one, which stays if anything goes wrong.
get_tools() {
  echo "Getting the newest yt-dlp…"
  rm -rf "$APP/venv.new"
  python3 -m venv "$APP/venv.new"
  "$APP/venv.new/bin/python" -m pip install --quiet --disable-pip-version-check --only-binary :all: "yt-dlp[default]" ytmusicapi
  rm -rf "$APP/venv"
  mv "$APP/venv.new" "$APP/venv"
}

# Tries it as the service's kind of user, not as root.
try_it() {
  echo "Trying it out (up to a minute)…"
  systemd-run --quiet --pipe --wait --collect -p DynamicUser=yes -p ProtectHome=yes -p PrivateTmp=yes -E HOME=/tmp \
    "$APP/venv/bin/python" "$APP/youtube_helper.py" check
}

case "${1:-install}" in
  install)
    for f in youtube_helper.py "$UNIT"; do
      [ -f "$HERE/$f" ] || { echo "$f has to be in the same folder as this script."; exit 1; }
    done
    pacman -S --needed --noconfirm python deno # deno runs YouTube's own player code for yt-dlp
    user=$(sed -n 's/^YOUTUBE_HELPER_USER=//p' "$SETTINGS" 2>/dev/null || true)
    echo "Which Tailscale login may use it? It's the one shown at the top right of Tailscale's admin page."
    read -rp "Login (${user:-like name@example.com or name@github}${user:+, Enter keeps it}): " typed
    user=${typed:-$user}
    [[ "$user" =~ ^[^[:space:]]+@[^[:space:]]+$ ]] || { echo "That doesn't look like a Tailscale login. Nothing was changed."; exit 1; }
    install -d "$APP"
    install -m 644 "$HERE/youtube_helper.py" "$APP/"
    [ "$HERE" = "$APP" ] || install -m 755 "$HERE/install.sh" "$APP/"
    [ "$HERE" = "$APP" ] || install -m 644 "$HERE/$UNIT" "$APP/"
    (umask 077; printf 'YOUTUBE_HELPER_USER=%s\nYOUTUBE_HELPER_PORT=8445\n' "$user" > "$SETTINGS")
    get_tools
    install -m 644 "$HERE/$UNIT" /etc/systemd/system/
    systemctl daemon-reload
    systemctl enable --quiet "$UNIT"
    systemctl restart "$UNIT"
    try_it && echo "Installed. The last step is in README.md: giving it a private address with Tailscale."
    ;;
  update)
    get_tools
    systemctl restart "$UNIT"
    try_it
    ;;
  remove)
    systemctl disable --now "$UNIT" 2>/dev/null || true
    rm -rf "$APP" "$SETTINGS" "/etc/systemd/system/$UNIT" /var/cache/linked-player-youtube /var/cache/private/linked-player-youtube
    systemctl daemon-reload
    echo "Removed. If you gave it an address, take that off too: sudo tailscale serve --https=8445 off"
    ;;
  *) sed -n '2,6p' "$0"; exit 1 ;;
esac
