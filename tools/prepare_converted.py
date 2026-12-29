#!/usr/bin/env python3
"""
Makes Navidrome convert every song ahead of time, so the apps get ready-made copies instead of
waiting for the server to convert while they listen.

Navidrome keeps each converted song in its transcoding cache. This script asks it for every song
in each format (exactly as the apps ask), reads it to the end and throws it away; Navidrome keeps
its copy. Run it on the server itself, so nothing goes over the internet:

    python3 prepare_converted.py --user YOUR_NAVIDROME_USER
    python3 prepare_converted.py --user me --formats mp3:320            # only 320 kbps MP3
    python3 prepare_converted.py --user me --formats mp3:320,opus:192   # MP3 and Opus (default)

It asks for your password (or reads NAVIDROME_PASSWORD), shows how much room the copies need, and
asks before starting. Running it again is quick: songs already converted come from the cache.

IMPORTANT: the cache must be big enough to hold them, or Navidrome throws the oldest away. Set
TranscodingCacheSize in /etc/navidrome/navidrome.toml to at least the size this script shows
(see docs/SERVER_SETUP.md → "Converting the library ahead of time"). Needs Python 3.8+ only.
"""
import argparse
import concurrent.futures
import getpass
import hashlib
import json
import os
import secrets
import sys
import threading
import time
import urllib.parse
import urllib.request

CLIENT = "LinkedPlayer"  # the same name the apps use
API = "1.16.1"


def auth(user, password):
    salt = secrets.token_hex(6)
    token = hashlib.md5((password + salt).encode("utf-8")).hexdigest()
    return {"u": user, "t": token, "s": salt, "v": API, "c": CLIENT, "f": "json"}


def call(server, params, endpoint):
    url = f"{server.rstrip('/')}/rest/{endpoint}?" + urllib.parse.urlencode(params)
    with urllib.request.urlopen(url, timeout=60) as r:
        body = json.load(r)["subsonic-response"]
    if body.get("status") != "ok":
        raise SystemExit("Navidrome said: " + body.get("error", {}).get("message", "error"))
    return body


def all_songs(server, base):
    """Every song: search3 with an empty query, 500 at a time."""
    songs, offset = [], 0
    while True:
        p = dict(base, query="", songCount=500, songOffset=offset, artistCount=0, albumCount=0)
        page = call(server, p, "search3").get("searchResult3", {}).get("song", [])
        songs += [s for s in page if not s.get("isVideo")]
        if len(page) < 500:
            return songs
        offset += 500


def stream_params(base, song_id, fmt, kbps):
    """Exactly what the apps send, so Navidrome's cache serves them."""
    p = dict(base, id=song_id, format=fmt, maxBitRate=kbps)
    p.pop("f", None)
    if fmt == "mp3":
        p["estimateContentLength"] = "true"
    return p


def convert(server, base, song, fmt, kbps):
    url = f"{server.rstrip('/')}/rest/stream?" + urllib.parse.urlencode(stream_params(base, song["id"], fmt, kbps))
    started = time.time()
    size = 0
    with urllib.request.urlopen(url, timeout=600) as r:
        while True:
            chunk = r.read(1 << 16)
            if not chunk:
                break
            size += len(chunk)
    return size, time.time() - started


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--server", default="http://localhost:4533", help="Navidrome's address (default: %(default)s)")
    ap.add_argument("--user", required=True, help="your Navidrome user name")
    ap.add_argument("--formats", default="mp3:320,opus:192", help="format:kbps list (default: %(default)s)")
    ap.add_argument("--workers", type=int, default=2, help="songs converted at once (default: %(default)s)")
    ap.add_argument("--yes", action="store_true", help="don't ask before starting")
    args = ap.parse_args()

    formats = []
    for f in args.formats.split(","):
        name, _, kbps = f.strip().partition(":")
        if name not in ("mp3", "opus", "aac") or not kbps.isdigit():
            sys.exit(f"Not a format: {f} (use e.g. mp3:320 or opus:192)")
        formats.append((name, int(kbps)))

    password = os.environ.get("NAVIDROME_PASSWORD") or getpass.getpass(f"Navidrome password for {args.user}: ")
    base = auth(args.user, password)
    call(args.server, base, "ping")
    songs = all_songs(args.server, base)
    seconds = sum(int(s.get("duration") or 0) for s in songs)
    print(f"{len(songs)} songs, {seconds / 3600:.0f} hours of music.")
    total_gb = 0.0
    for fmt, kbps in formats:
        gb = seconds * kbps * 1000 / 8 / 1e9
        total_gb += gb
        print(f"  {fmt.upper()} {kbps} kbps: about {gb:.0f} GB")
    print(f"Navidrome's transcoding cache needs at least {total_gb * 1.1:.0f} GB "
          f"(TranscodingCacheSize = \"{max(1, round(total_gb * 1.1))}GB\").")
    if not args.yes and input("Start? (y/n) ").strip().lower() != "y":
        return

    jobs = [(s, fmt, kbps) for fmt, kbps in formats for s in songs]
    lock = threading.Lock()
    done = failed = 0
    made = 0
    started = time.time()

    def work(job):
        nonlocal done, failed, made
        song, fmt, kbps = job
        try:
            size, took = convert(args.server, base, song, fmt, kbps)
            with lock:
                done += 1
                made += size
        except Exception as e:  # noqa: BLE001 - one bad file shouldn't stop the rest
            with lock:
                failed += 1
                print(f"\n  couldn't convert {song.get('artist', '?')} - {song.get('title', '?')} ({fmt}): {e}")
        with lock:
            n = done + failed
            rate = n / max(1, time.time() - started)
            left = (len(jobs) - n) / rate / 60 if rate else 0
            print(f"\r{n}/{len(jobs)} done, {made / 1e9:.1f} GB, about {left:.0f} min left   ", end="", flush=True)

    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, args.workers)) as pool:
        list(pool.map(work, jobs))
    print(f"\nFinished: {done} converted, {failed} failed, in {(time.time() - started) / 60:.0f} min.")


if __name__ == "__main__":
    main()
