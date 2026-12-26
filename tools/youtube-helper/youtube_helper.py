#!/usr/bin/env python3
"""Linked Player's YouTube helper: runs on the home server, finds songs on YouTube Music and passes
their sound on to the app. A trial (Dec 2026): no sign-in, nothing is saved. See README.md here.

  youtube_helper.py            answer the app, on 127.0.0.1 only (`tailscale serve` puts https in front)
  youtube_helper.py check      try it: search, open a song and read all of it, as the app would

It's unofficial: YouTube changes things now and then, and then yt-dlp has to be updated (install.sh update).

What it answers (all GET, JSON unless it says otherwise):
  /status          {"ytdlp": version}
  /search?q=…      {"songs": [{"id", "title", "artists", "album", "duration", "cover"}]}
  /song/ID         {"codec", "bitrate", "size"}: opens the song without playing it; says why if it can't
  /stream/ID       the song's sound (with Range, so the player can jump around in it)
Something that didn't work is {"error": "a sentence for the owner"}.
"""
import json, os, re, sys, threading, time
import urllib.parse, urllib.request
from http.client import HTTPException
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(os.environ.get("YOUTUBE_HELPER_PORT", "8445"))
# Only this Tailscale login gets an answer. `tailscale serve` says who is asking, and removes the
# header from requests that bring their own.
ONLY_USER = os.environ.get("YOUTUBE_HELPER_USER", "").strip().lower()
USER_HEADER = "Tailscale-User-Login"

ID = re.compile(r"[A-Za-z0-9_-]{11}")
# YouTube slows down a reader that asks for a whole song at once: ask for pieces, as yt-dlp does.
PIECE = 4 * 1024 * 1024
BLOCK = 64 * 1024
# How often a song may be opened again when YouTube stops in the middle of it.
REOPENS = 3


class Problem(Exception):
    """Something to tell the owner, in plain words."""

    def __init__(self, text, status=502):
        super().__init__(text)
        self.status = status


def log(text):
    print(text, flush=True)  # systemd keeps it: journalctl -u linked-player-youtube


# ---------------- YouTube ----------------


UPDATE = "YouTube didn't open this song. If that happens with every song, update the helper."


def plain_reason(error):
    """yt-dlp's error in words the owner can use."""
    text = re.sub(r"\x1b\[[0-9;]*m", "", str(error))
    low = text.lower()
    if "not a bot" in low:
        return "YouTube wants a sign-in from this server for now. Try again later."
    if "requested format" in low:  # yt-dlp found nothing it can use: YouTube changed something
        return UPDATE
    if "premium" in low:
        return "This song is only for YouTube Premium members."
    if "confirm your age" in low or "age-restricted" in low:
        return "This song needs a signed-in YouTube account (age limit)."
    if "unavailable" in low or "not available" in low or "private video" in low:
        return "This song isn't available on YouTube here."
    return UPDATE


class Quiet:
    """yt-dlp's own messages: its errors come back as exceptions, and are logged once from there."""

    def debug(self, text):
        pass

    warning = error = debug


class YouTube:
    """Finding and opening songs, through ytmusicapi and yt-dlp."""

    def __init__(self):
        self._search = None
        self._search_lock = threading.Lock()

    def version(self):
        from yt_dlp.version import __version__

        return __version__

    def search(self, text):
        from ytmusicapi import YTMusic

        try:
            with self._search_lock:  # one at a time: it's one connection
                self._search = self._search or YTMusic()
                return self._search.search(text, filter="songs", limit=25)
        except Exception as e:
            self._search = None  # a new start next time
            log(f"Search failed: {type(e).__name__}: {e}")
            raise Problem("YouTube Music didn't answer the search. If that keeps happening, update the helper.")

    def open(self, song):
        """The address of a song's sound, and what's needed to read it."""
        from yt_dlp import YoutubeDL

        options = {
            "quiet": True,
            "logger": Quiet(),
            "no_warnings": True,
            "noplaylist": True,
            "skip_download": True,
            "socket_timeout": 15,
            # One file that can be read from any point, not a list of little ones.
            "format": "bestaudio[protocol^=http][protocol!*=dash]",
            "js_runtimes": {"deno": {}, "node": {}},
        }
        try:
            with YoutubeDL(options) as ydl:
                info = ydl.extract_info(f"https://www.youtube.com/watch?v={song}", download=False)
        except Exception as e:
            log(f"Opening {song} failed: {e}")
            raise Problem(plain_reason(e))
        return {
            "url": info["url"],
            "headers": info.get("http_headers") or {},
            "size": info.get("filesize") or 0,
            "codec": (info.get("acodec") or "").split(".")[0],
            "bitrate": round(info.get("abr") or 0),
            "type": "audio/webm" if info.get("ext") == "webm" else "audio/mp4",
        }


def expires(url, now):
    """When a song's address stops working (seconds), 5 minutes early to be safe."""
    at = urllib.parse.parse_qs(urllib.parse.urlsplit(url).query).get("expire", [""])[0]
    return int(at) - 300 if at.isdigit() else now + 3600


class Songs:
    """The songs that were opened, so jumping around in one doesn't open it again."""

    def __init__(self, youtube):
        self.youtube = youtube
        self._lock = threading.Lock()
        self._open = {}
        self._each = {}

    def get(self, song, instead_of=None):
        """The open song. [instead_of]: its address that just stopped working."""
        with self._lock:
            one = self._each.setdefault(song, threading.Lock())
        with one:  # two requests for the same song open it once
            now = time.time()
            with self._lock:
                found = self._open.get(song)
            if found and found["until"] > now and found["url"] != instead_of:
                return found
            started = time.monotonic()
            opened = self.youtube.open(song)
            opened["until"] = expires(opened["url"], now)
            log(f"Opened {song} in {time.monotonic() - started:.1f} s ({opened['codec']} {opened['bitrate']} kbps)")
            with self._lock:
                self._open = {k: v for k, v in self._open.items() if v["until"] > now}
                self._each = {k: v for k, v in self._each.items() if k in self._open or v.locked()}
                self._open[song] = opened
            return opened


def song_from(found):
    """What the app needs of a search result; None for something that can't be played."""
    if not ID.fullmatch(found.get("videoId") or "") or found.get("isAvailable") is False:
        return None
    covers = found.get("thumbnails") or []
    cover = covers[-1]["url"] if covers else ""
    return {
        "id": found["videoId"],
        "title": found.get("title") or "",
        "artists": [a["name"] for a in found.get("artists") or [] if a.get("name")],
        "album": (found.get("album") or {}).get("name") or "",
        "duration": found.get("duration_seconds") or 0,
        # The same picture, big enough for Now Playing.
        "cover": re.sub(r"=w\d+-h\d+", "=w544-h544", cover),
    }


# ---------------- Reading a song ----------------


def read_range(header, size):
    """What "bytes=…" asks for, as (first, last); None for the whole song. ValueError if it's past the end."""
    m = re.fullmatch(r"bytes=(\d*)-(\d*)", (header or "").strip())
    if not m or m.groups() == ("", ""):
        return None
    first, last = m.groups()
    if not first:  # the last so many bytes
        if int(last) == 0:
            raise ValueError
        return max(0, size - int(last)), size - 1
    first, last = int(first), min(int(last) if last else size - 1, size - 1)
    if first >= size or last < first:
        raise ValueError
    return first, last


def ask(opened, first, last):
    request = urllib.request.Request(opened["url"], headers={**opened["headers"], "Range": f"bytes={first}-{last}"})
    return urllib.request.urlopen(request, timeout=20)


def size_of(songs, song):
    """The open song with its size, which YouTube doesn't always say beforehand."""
    opened = songs.get(song)
    if not opened["size"]:
        for again in range(2):
            try:
                with ask(opened, 0, 1) as answer:
                    opened["size"] = int((answer.headers.get("Content-Range") or "").rpartition("/")[2])
                break
            except (OSError, HTTPException, ValueError) as e:
                log(f"Couldn't read the size of {song}: {e}")
                if again:
                    raise Problem("YouTube opened this song but didn't send any of it. Update the helper if that keeps happening.")
                opened = songs.get(song, instead_of=opened["url"])
    return opened


def pieces(songs, song, first, last):
    """The song's bytes from [first] to [last]. When YouTube stops in the middle, the song is opened
    again and goes on where it was; Problem when that doesn't help."""
    at, reopened = first, 0
    opened = songs.get(song)
    while at <= last:
        before = at
        trouble = "the connection ended"
        try:
            with ask(opened, at, min(at + PIECE - 1, last)) as answer:
                if answer.status != 206 and at > 0:
                    raise OSError("YouTube sent the song from its start again")
                while at <= last:
                    block = answer.read(min(BLOCK, last - at + 1))
                    if not block:
                        break
                    at += len(block)
                    yield block
        except (OSError, HTTPException) as e:
            trouble = str(e)
        if at == before:
            if reopened == REOPENS:
                raise Problem(f"YouTube stopped sending this song after {at} bytes.")
            reopened += 1
            log(f"{song} stopped at byte {at} ({trouble}): opening it again")
            was, opened = opened, songs.get(song, instead_of=opened["url"])
            # Going on in the middle only works in the very same file.
            if opened["codec"] != was["codec"] or opened["size"] not in (0, was["size"]):
                raise Problem("YouTube stopped in the middle of this song, and sent another version of it after that.")
        else:
            reopened = 0


# ---------------- Answering the app ----------------


def make_handler(youtube, only_user):
    songs = Songs(youtube)

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"
        timeout = 60

        def do_GET(self):
            self.sent = False
            try:
                self.route()
            except Problem as e:
                self.fail(e.status, str(e))
            except (BrokenPipeError, ConnectionResetError, TimeoutError):
                self.close_connection = True  # the app went on to another song
            except Exception as e:
                log(f"{self.path.split('?')[0]}: {type(e).__name__}: {e}")
                self.fail(500, "The helper ran into a problem. Its log says more.")

        def route(self):
            if not only_user:
                raise Problem("The helper doesn't know who may use it yet: run install.sh again.", 403)
            if (self.headers.get(USER_HEADER) or "").strip().lower() != only_user:
                raise Problem("This helper only answers its owner, over Tailscale.", 403)
            url = urllib.parse.urlsplit(self.path)
            what, _, song = url.path.strip("/").partition("/")
            if what in ("song", "stream") and not ID.fullmatch(song):
                raise Problem("That's not a YouTube song.", 404)
            if what == "status":
                self.json({"ytdlp": youtube.version()})
            elif what == "search":
                text = urllib.parse.parse_qs(url.query).get("q", [""])[0].strip()[:200]
                found = youtube.search(text) if text else []
                self.json({"songs": [s for s in map(song_from, found) if s]})
            elif what == "song":
                opened = size_of(songs, song)
                self.json({k: opened[k] for k in ("codec", "bitrate", "size")})
            elif what == "stream":
                self.stream(song)
            else:
                raise Problem("Nothing here.", 404)

        def stream(self, song):
            opened = size_of(songs, song)
            size = opened["size"]
            try:
                part = read_range(self.headers.get("Range"), size)
            except ValueError:
                self.head(416, {"Content-Range": f"bytes */{size}", "Content-Length": "0"})
                return
            first, last = part or (0, size - 1)
            body = pieces(songs, song, first, last)
            start = next(body)  # nothing is promised until YouTube really sends something
            headers = {"Content-Type": opened["type"], "Accept-Ranges": "bytes", "Content-Length": str(last - first + 1)}
            if part:
                headers["Content-Range"] = f"bytes {first}-{last}/{size}"
            # A paused player stops reading: that's no reason to hang up on it.
            self.connection.settimeout(3600)
            self.head(206 if part else 200, headers)
            self.wfile.write(start)
            for block in body:
                self.wfile.write(block)
            self.connection.settimeout(self.timeout)

        def head(self, status, headers):
            self.sent = True
            self.send_response(status)
            for k, v in headers.items():
                self.send_header(k, v)
            self.end_headers()

        def json(self, what, status=200):
            body = json.dumps(what, ensure_ascii=False).encode()
            self.head(status, {"Content-Type": "application/json; charset=utf-8", "Content-Length": str(len(body))})
            self.wfile.write(body)

        def fail(self, status, text):
            log(f"{self.path.split('?')[0]}: {text}")
            self.close_connection = True
            if not self.sent:  # else the song just ends early, which the app notices
                try:
                    self.json({"error": text}, status)
                except OSError:
                    pass

        def log_message(self, *args):
            pass  # searches and songs aren't written down one by one

    return Handler


def check():
    """The whole way once, on the server: this is what the app needs to work."""
    youtube = YouTube()
    print(f"yt-dlp {youtube.version()}")
    try:
        found = [s for s in map(song_from, youtube.search("Miles Davis So What")) if s]
        if not found:
            raise Problem("The search worked, but found nothing.")
        print(f"Search works: {len(found)} songs, first \"{found[0]['title']}\" by {', '.join(found[0]['artists'])}")
        songs, song = Songs(youtube), found[0]["id"]
        opened = size_of(songs, song)
        started, got = time.monotonic(), 0
        for block in pieces(songs, song, 0, opened["size"] - 1):
            got += len(block)
        print(f"Read the whole song: {got / 1e6:.1f} MB in {time.monotonic() - started:.0f} s")
    except Problem as e:
        print(f"It doesn't work: {e}")
        return 1
    print("All good.")
    return 0


def main():
    if sys.argv[1:] == ["check"]:
        sys.exit(check())
    if sys.argv[1:]:
        sys.exit(__doc__)
    if not ONLY_USER:
        log("YOUTUBE_HELPER_USER isn't set: nobody will get an answer.")
    server = ThreadingHTTPServer(("127.0.0.1", PORT), make_handler(YouTube(), ONLY_USER))
    server.daemon_threads = True
    log(f"Listening on 127.0.0.1:{PORT}")
    server.serve_forever()


if __name__ == "__main__":
    main()
