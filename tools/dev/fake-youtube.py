#!/usr/bin/env python3
"""The YouTube helper with a made-up YouTube behind it, for trying the Windows app here: a search
finds the fake library's songs under other names, and they really play. Anyone may use it.

Usage: fake-youtube.py LIBRARY PORT

Searching "nothing" finds nothing, "broken" is a search that fails, "slow" takes 5 seconds, and
"Private Song" is a song that doesn't open.
"""
import glob, http.server, os, sys, threading, time, urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "../youtube-helper"))
import youtube_helper as helper

LIB, PORT = os.path.abspath(sys.argv[1]), int(sys.argv[2])
FILES = sorted(glob.glob(LIB + "/*/*/01 - *.flac"))[:7]
NAMES = ["Slow Orbit (Live at the Observatory)", "Private Song", "Paper Lanterns", "A Very Long Song Name That Doesn't Fit in One Line However Wide the Window Happens to Be",
         "Halfway Home", "Tidewater", "Glass Morning"]


class Files(http.server.BaseHTTPRequestHandler):
    """Where YouTube keeps its songs and covers."""

    def do_GET(self):
        data = open(urllib.parse.unquote(urllib.parse.urlsplit(self.path).path).split("=w")[0], "rb").read()
        part = (self.headers.get("Range") or "").removeprefix("bytes=").split("-")
        first, last = (int(part[0]), min(int(part[1]), len(data) - 1)) if len(part) == 2 else (0, len(data) - 1)
        self.send_response(206 if len(part) == 2 else 200)
        self.send_header("Content-Range", f"bytes {first}-{last}/{len(data)}")
        self.send_header("Content-Length", str(last - first + 1))
        self.end_headers()
        self.wfile.write(data[first:last + 1])

    def log_message(self, *args):
        pass


files = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Files)
threading.Thread(target=files.serve_forever, daemon=True).start()
address = lambda path: f"http://127.0.0.1:{files.server_port}{urllib.parse.quote(path)}"


class MadeUp:
    def version(self):
        return "2026.12.12"

    def search(self, text):
        if text == "broken":
            raise helper.Problem("YouTube Music didn't answer the search.")
        time.sleep(5 if text == "slow" else 0.1)
        return [] if text == "nothing" else [{
            "videoId": f"madeupsong{i}", "title": NAMES[i], "artists": [{"name": f.split("/")[-3]}] + [{"name": "Maren Vale"}] * (i == 2),
            "album": {"name": f.split("/")[-2][7:]}, "duration_seconds": 15 + i,
            "thumbnails": [{"url": address(os.path.dirname(f) + "/cover.jpg") + "=w544-h544-l90-rj"}],
        } for i, f in enumerate(FILES)]

    def open(self, song):
        i = int(song[-1])
        if NAMES[i] == "Private Song":
            raise helper.Problem("This song isn't available on YouTube here.")
        return {"url": address(FILES[i]), "headers": {}, "size": os.path.getsize(FILES[i]), "codec": "flac", "bitrate": 700, "type": "audio/flac"}


class Handler(helper.make_handler(MadeUp(), "anyone")):
    def parse_request(self):
        ok = super().parse_request()
        if ok:
            self.headers[helper.USER_HEADER] = "anyone"
            print(self.path, flush=True)
        return ok


server = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
server.daemon_threads = True
print(f"Made-up YouTube helper on http://127.0.0.1:{server.server_port}", flush=True)
server.serve_forever()
