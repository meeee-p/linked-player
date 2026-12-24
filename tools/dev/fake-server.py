#!/usr/bin/env python3
"""A made-up Navidrome for trying the apps in the cloud: serves the folders of fake-library.py over
the Subsonic API (any user name and password), with stars, playlists (so sync and "Copy to
Navidrome" work), covers, streams and downloads. Everything is kept in memory.

Usage: fake-server.py LIBRARY [PORT]     prints each request but the covers' (and "changed" ones' values)
"""
import http.server, json, os, re, sys, threading, time, urllib.parse

LIB, PORT = sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 4533
SONGS, ALBUMS, STARS, LISTS, LOCK = {}, {}, {}, {}, threading.RLock()
START = time.time()


def scan():
    for folder, _, files in sorted(os.walk(LIB)):
        m = re.search(r"([^/]+)/(\d{4}) - ([^/]+)$", folder)
        for f in sorted(files):
            t = re.match(r"(\d+) - (.+)\.flac$", f)
            if not m or not t:
                continue
            artist, year, album = m.groups()
            al, path = f"al-{album}".replace(" ", ""), os.path.join(folder, f)
            ALBUMS[al] = os.path.join(folder, "cover.jpg")
            n, title = int(t[1]), t[2]
            SONGS[f"{al}-{n}"] = {
                "path": path,
                "json": {
                    "id": f"{al}-{n}", "title": title, "artist": artist, "album": album, "albumId": al, "coverArt": al,
                    "albumArtists": [{"id": artist, "name": artist}], "track": n, "discNumber": 1, "year": int(year),
                    "genre": "Pop", "duration": 15 + (n * 7 + len(title)) % 16, "size": os.path.getsize(path),
                    "suffix": "flac", "bitRate": 700, "samplingRate": 44100, "bitDepth": 16, "path": path[len(LIB):].strip("/"),
                    "created": f"{2024 + len(ALBUMS) // 7}-0{1 + len(ALBUMS) % 7}-1{n}T12:00:00Z",
                    "replayGain": {"trackGain": -3.0 - n, "albumGain": -5.0},
                },
            }


def listing(i, songs=False):
    p = LISTS[i]
    out = {"id": i, "name": p["name"], "comment": p["comment"], "songCount": len(p["songs"]), "owner": p["owner"], "public": False}
    return out | ({"entry": [SONGS[s]["json"] for s in p["songs"]]} if songs else {})


def answer(method, q):
    one = lambda k: q.get(k, [""])[0]
    if method == "ping":
        return {"type": "navidrome", "serverVersion": "0.64.0 (made up)"}
    if method in ("getScanStatus", "startScan"):
        return {"scanStatus": {"scanning": False, "count": len(SONGS), "folderCount": len(ALBUMS), "lastScan": "2026-12-01T03:00:00Z"}}
    if method == "search3":
        at = int(one("songOffset") or 0)
        return {"searchResult3": {"song": [s["json"] for s in list(SONGS.values())[at:at + int(one("songCount") or 20)]]}}
    if method == "getSong":
        return {"song": SONGS[one("id")]["json"]}
    if method == "getSimilarSongs":
        return {"similarSongs": {"song": [s["json"] for s in list(SONGS.values())[::4]]}}
    if method == "getStarred2":
        return {"starred2": {"song": [{"id": i} for i in STARS if i in SONGS], "album": [{"id": i} for i in STARS if i in ALBUMS]}}
    if method in ("star", "unstar"):
        for i in q.get("id", []) + q.get("albumId", []):
            STARS.pop(i, None) if method == "unstar" else STARS.setdefault(i, True)
        return {}
    if method == "getPlaylists":
        return {"playlists": {"playlist": [listing(i) for i in LISTS]}}
    if method == "getPlaylist":
        return {"playlist": listing(one("id"), True)}
    if method == "createPlaylist":
        i = one("playlistId") or f"pl-{len(LISTS) + 1}"
        old = LISTS.setdefault(i, {"name": one("name"), "comment": "", "songs": [], "owner": one("u")})
        old["songs"] = [s for s in q.get("songId", []) if s in SONGS]
        return {"playlist": listing(i)}
    if method == "updatePlaylist":
        LISTS[one("playlistId")].update({k: one(k) for k in ("name", "comment") if k in q})
        return {}
    if method == "deletePlaylist":
        LISTS.pop(one("id"), None)
        return {}
    raise KeyError(method)


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def do_POST(self):
        self.handle_it(self.rfile.read(int(self.headers.get("Content-Length", 0))).decode())

    def do_GET(self):
        self.handle_it("")

    def handle_it(self, body):
        u = urllib.parse.urlparse(self.path)
        q = urllib.parse.parse_qs(u.query + "&" + body, keep_blank_values=True)
        method = u.path.rsplit("/", 1)[-1].removesuffix(".view")
        if method != "getCoverArt":
            told = {k: [x if len(x) < 80 else f"({len(x)} letters)" for x in v] for k, v in q.items() if k not in "utsvcf"}
            print(f"{time.time() - START:7.1f} {method} {json.dumps(told, ensure_ascii=False)}", flush=True)
        try:
            if method in ("stream", "download", "getCoverArt"):
                i = q["id"][0]
                return self.send_file(ALBUMS[i] if method == "getCoverArt" else SONGS[i]["path"])
            with LOCK:
                out = {"status": "ok", "version": "1.16.1"} | answer(method, q)
        except (KeyError, IndexError):
            out = {"status": "failed", "error": {"code": 70, "message": "data not found"}}
        self.send_bytes(200, "application/json", json.dumps({"subsonic-response": out}).encode(), {})

    def send_file(self, path):
        data = open(path, "rb").read()
        kind = "image/jpeg" if path.endswith("jpg") else "audio/flac"
        part = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        if not part:
            return self.send_bytes(200, kind, data, {"Accept-Ranges": "bytes"})
        a, b = int(part[1]), min(int(part[2] or len(data) - 1), len(data) - 1)
        self.send_bytes(206, kind, data[a:b + 1], {"Accept-Ranges": "bytes", "Content-Range": f"bytes {a}-{b}/{len(data)}"})

    def send_bytes(self, code, kind, data, more):
        self.send_response(code)
        for k, v in ({"Content-Type": kind, "Content-Length": str(len(data))} | more).items():
            self.send_header(k, v)
        self.end_headers()
        try:
            self.wfile.write(data)
        except OSError:
            self.close_connection = True


if __name__ == "__main__":
    scan()
    server = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    server.daemon_threads = True
    print(f"{len(SONGS)} songs on http://127.0.0.1:{server.server_port}", flush=True)
    server.serve_forever()
