#!/usr/bin/env python3
"""Goes through the Windows app's screens, menus and dialogs in a fixed order and takes a picture of
each, to see that a change to the code left them alone: tour one build, tour another, compare.

  windows-tour.py run OUT [--app PATH] [--light] [--only NAME]   pictures → OUT/*.png
  windows-tour.py compare OUT1 OUT2                              lists the pictures that differ

Each tour has its own virtual screen, server and data; one run at a time.
"""
import json, os, shutil, subprocess, sys, tempfile, time
from concurrent.futures import ThreadPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__))
LIB = os.path.join(os.environ.get("XDG_CACHE_HOME", os.path.expanduser("~/.cache")), "linked-player-check", "fake-library")


def song(album, n):
    folder = next(os.path.join(a, d) for a in map(lambda x: os.path.join(LIB, x), sorted(os.listdir(LIB))) for d in sorted(os.listdir(a)) if d.endswith(album))
    return "file:" + os.path.join(folder, next(f for f in sorted(os.listdir(folder)) if f.startswith(f"{n:02d}")))


def seed(data, port, youtube):
    """Two of the artists are on the PC, the rest only on the server; links, playlists and plays."""
    now, day = int(time.time()), 86400
    server = lambda album, n: f"al-{album.replace(' ', '')}-{n}"
    orbit, lights, bloom = "Orbit", "Northern Lights", "Late Bloom"
    links = [
        {"id": "g1", "songIds": [song(orbit, n) for n in (2, 3, 4)], "color": -893634},
        {"id": "g2", "songIds": [song(lights, 1), song(lights, 2)], "name": "Opening"},
        {"id": "g3", "songIds": [server("City Sleeps", 4), server("City Sleeps", 5)]},
    ]
    mix = [song(orbit, n) for n in (1, 2, 3, 4)] + [server("City Sleeps", n) for n in (1, 2, 3, 4, 5)] + [song(bloom, n) for n in (2, 3, 4)] + ["missing-song-1"]
    all_ids = [song(a, n) for a, c in ((orbit, 5), (lights, 6), (bloom, 5)) for n in range(1, c + 1)] + [server("Salt & Honey", n) for n in range(1, 7)]
    plays = [{"song": all_ids[(i * i) % len(all_ids)], "start": now - 3600 - i * 7919, "length": 25} for i in range(400)]
    library = {
        "favorites": [song(orbit, 3), server("City Sleeps", 2), song(lights, 4)],
        "favoriteAlbums": [], "favoriteArtists": ["kepler"], "groups": links,
        "playlists": [
            {"id": "p1", "name": "Night Drive", "description": "For the road home.", "favorite": True, "songIds": mix, "groups": [{"id": "pg1", "songIds": mix[9:11], "color": -10511688}]},
            {"id": "p2", "name": "Empty One", "description": "", "favorite": False, "songIds": [], "groups": []},
        ],
        "plays": plays[::-1], "history": [{"song": p["song"], "at": p["start"] * 1000} for p in plays[:30]], "historyClearedAt": 0,
    }
    folders = "\n".join(os.path.join(LIB, a) for a in ("Aurora Lane", "Kepler"))
    os.makedirs(data, exist_ok=True)
    put = lambda name, v: json.dump(v, open(os.path.join(data, name), "w"))
    put("library.json", library)
    put("server.json", {"url": f"http://127.0.0.1:{port}", "user": "tour", "salt": "00", "token": "00"})
    put("settings.json", {"musicFolders": folders, "theme": "Light" if "--light" in sys.argv else "Dark", "showUpNext": True, "downloadFolder": os.path.join(data, "downloads"),
                          "volume": 70} | ({"youtubeOn": True, "youtubeHelper": f"http://127.0.0.1:{youtube}"} if youtube else {}))


# The tours, run side by side, each in an app of its own. One stop a line: a name, then what to do
# before its picture. c = click, cc = double-click, r = right-click, d = drag (from, to), s = turn the
# wheel there (steps, up if negative), k = key, t = type (_ = space), z = size of the window,
# w = wait (seconds). Points are
# pixels in the 1280x850 window.
TOURS = {
    "pages": """
        home            w 1
        album-menu      r 380 280
        album           k Escape c 380 280
        song-menu       r 560 446
        album-more      k Escape w .3 c 900 340
        album-shuffle   k Escape w .3 r 603 340
        artist-of       k Escape w .3 c 608 275
        artist-scroll   s 600 600 5
        back            k alt+Left c 298 180
        artists         c 84 176
        artists-fav     c 866 164
        albums          c 86 212
        albums-sort     c 756 164
        songs           k Escape c 82 248
        songs-scroll    s 600 600 8
        songs-sort      c 86 212 c 82 248 c 546 160
        songs-select    k Escape w .3 c 560 300 c 560 408 w .7
        select-menu     r 560 408
        songs-fav       k Escape w .3 k Escape w .3 c 654 160
        linked          c 82 284
        linked-fold     c 500 292
        linked-find     c 500 292 c 700 145 t glow
        duplicates      c 96 320
        most-played     c 104 430
        recent          c 116 466
        never           c 106 502
        search          c 130 63 t night w .5
        search-none     t zzz w .5
        small-albums    z 920 620 c 86 212 w .4
        small-album     c 380 300 w .4
        small-playlist  s 100 440 10 w .3 c 100 440 w .4
    """,
    "queue": """
        queue-before    c 380 280 w .5 cc 560 402 w 1.2 c 390 74 w .3 k Escape
        queue-added     r 560 402 w .4 c 640 493 w .5 r 560 490 w .4 c 640 581 w .8
        queue-dragged   d 1247 338 1247 598 w .5
        queue-in        d 1247 598 1247 338 w .5
        queue-shuffled  c 1036 235 w .8
        queue-jumped    c 1100 598 w 1.2 c 390 74 w .5
        queue-linked    cc 560 446 w 1.2 c 390 74 w .5
        queue-cleared   c 1230 442 w .5
        queue-last      cc 560 578 w 1.2 c 390 74 w .3 r 560 402 w .4 c 640 493 w .5
        queue-to-end    d 1247 338 1247 442 w .5
    """,
    "playing": """
        playing         c 380 280 w .5 cc 560 402 w 1.2 c 390 74 w .3
        now-playing     c 560 74 w 1
        np-group        k Escape w .5 cc 560 446 w 1.2 c 390 74 c 560 74 w 1
        np-group-part   c 1182 298 w .5
        quality         c 328 622
        np-artist       k Escape w .3 c 280 548 w 1
        queue-menu      r 1100 390
        queue-drag      k Escape w .3 d 1247 338 1247 450
        queue-remove    c 1219 338
        queue-link      c 1205 286 c 1100 380 c 1100 430
        queue-save      c 1205 286 w .3 c 1238 286
        player-menu     k Escape w .3 c 966 58
        sleep           c 1036 400 w .3
        sleep-on        c 820 402 w .3 c 966 58 c 1036 400
        repeat          k Escape w .3 c 486 74 c 486 74
        history         s 1100 500 -5 w 1
        upnext-off      c 1233 74 w .5
        np-playlist     c 100 538 cc 560 550 w 1.2 c 390 74 w .5
        np-playlist-big c 560 74 w 1
        np-small        z 920 620 w 1
        streaming       z 1280 850 w .5 k Escape w .5 s 600 700 5 cc 560 550 w 1.5 c 390 74 w .5
        settings-play   c 88 812 w .4
        queue-back      c 1233 74 w .5
        stats-year      c 84 140 w .3 c 78 740 w .7 c 822 164 w .4
        stats-bar       c 890 500
        stats-low       s 600 600 15
        stats-song      s 600 600 -15 w .3 s 600 600 4 w .3 c 500 640 w .7
        stats-after     c 100 538 w .3 c 78 740 w .5
    """,
    "dialogs": """
        playlist        c 100 538 w .4
        missing         c 600 326 w .3
        edit-playlist   k Escape w .3 c 850 406 w .4
        playlist-more   k Escape w .3 c 900 406
        row-more        k Escape w .3 c 882 550
        delete-playlist k Escape w .3 c 900 406 c 960 658
        playlist-find   k Escape w .3 c 700 145 t orb
        playlist-drag   c 98 574 c 100 538 d 912 498 912 720 w .5
        playlist-end    s 600 600 15
        empty           c 98 574
        add-music       c 340 503 w .5
        add-music-in    c 640 380 w .5
        add-music-two   c 640 432 w .3
        added           c 865 694 w .5
        favorites       k Escape w .3 c 110 394
        new-playlist    c 226 358
        named           t Road k Return w .5
        group-rename    c 82 284 c 723 346
        group-color     k Escape w .3 c 799 346 w .4
        group-move      k Escape w .3 c 903 389
        group-unlink    c 879 346 w .3
        show-artist     k Escape w .3 c 82 248 c 757 160 w .3
        show-kind       k Escape w .3 c 868 160
        select-add      k Escape w .3 c 560 300 c 560 408 w .7 c 740 800 w .3
    """,
    "settings": """
        tags            c 380 280 w .4 r 560 446 c 640 707 w .5
        album-tags      c 640 280 k Escape w .3 c 84 140 w .4 r 380 280 c 440 474 w .4
        server          c 640 280 k Escape w .3 c 82 776
        server-sync     c 402 196
        earlier         c 450 301 w .5
        server-stream   k Escape w .3 c 484 196
        server-down     c 586 196
        settings        c 88 812 w .4
        settings-sound  s 600 600 5
        settings-eq     c 883 233 w .4
        settings-eq-low s 600 600 5
        settings-low    s 600 600 30
        stats           c 78 740 w .7
    """,
    # Offline mode, turned on by hand.
    "offline": """
        server          c 82 776 w .5 c 883 670 w .4
        playlist        c 100 538 w .5
        only-playable   c 780 313 w .5
        find            c 700 145 t orb
        favorites       c 110 394 w .5
    """,
    # With the trial on, and a made-up helper (fake-youtube.py).
    "youtube": """
        in-library      c 130 63 t night w .5
        songs           c 860 164 w 1.5
        song-menu       r 560 420
        playing         k Escape w .3 cc 560 320 w 2 c 390 74 w .5
        now-playing     c 560 74 w 1
        quality         c 372 625 w .3
        queue-menu      k Escape w .3 k Escape w .5 r 1100 390
        after-failing   k Escape w .3 cc 560 372 w 4
        nothing         c 130 63 k ctrl+a t nothing w 1.2
        problem         k ctrl+a t broken w 1.2
        searching       k ctrl+a t slow w 1
        server          c 82 776 w .4 c 710 196 w .3
        checked         c 866 355 w 1.5
        off             c 884 281 w .5
        small           c 884 281 w .3 c 130 63 k ctrl+a t orbit w 1.2 z 920 620 w .5
    """,
}


class Tour:
    def __init__(self, out, app, number):
        self.n = 4610 + number  # the same names and server address every time, as they show in pictures
        self.state = os.path.join(tempfile.gettempdir(), f"lp-tour-{self.n}")
        self.data = os.path.join(self.state, "appdata", "Linked Player")
        self.env = os.environ | {"LP_STATE": self.state, "LP_DISPLAY": f":{self.n}", "DISPLAY": f":{self.n}", "LP_SHOTS": os.path.abspath(out), "LP_KEEP": "1"}
        if app:
            self.env["LP_APP"] = os.path.abspath(app)
        self.stops, self.shots, self.youtube = 0, [], None
        os.makedirs(out, exist_ok=True)

    def tool(self, *args):
        subprocess.run([os.path.join(HERE, "windows-app.sh"), *map(str, args)], env=self.env, check=True, stdout=subprocess.DEVNULL)

    def x(self, *args):
        subprocess.run(["xdotool", *map(str, args)], env=self.env, check=True)

    def open(self, name):
        os.makedirs(self.state, exist_ok=True)
        self.server = subprocess.Popen([sys.executable, os.path.join(HERE, "fake-server.py"), LIB, str(self.n)], stdout=subprocess.PIPE, text=True)
        port = self.server.stdout.readline().rsplit(":", 1)[-1].strip()
        subprocess.Popen(["cp", "/dev/stdin", os.path.join(self.env["LP_SHOTS"], f"{name}.requests.txt")], stdin=self.server.stdout)
        youtube = self.n + 1000 if name == "youtube" else None
        if youtube:
            self.youtube = subprocess.Popen([sys.executable, os.path.join(HERE, "fake-youtube.py"), LIB, str(youtube)], stdout=open(os.path.join(self.env["LP_SHOTS"], "helper.requests.txt"), "w"), stderr=subprocess.STDOUT)
        seed(self.data, port, youtube)
        self.tool("start")
        tree = subprocess.run(["xwininfo", "-root", "-tree"], env=self.env, capture_output=True, text=True, check=True).stdout
        self.window = next(line.split()[0] for line in tree.splitlines() if '"linked-player"' in line)

    def close(self):
        for shot in self.shots:
            shot.wait()
        self.tool("stop")
        self.server.terminate()
        if self.youtube:
            self.youtube.terminate()
        shutil.rmtree(self.state, ignore_errors=True)

    def stop(self, tour, line):
        name, *words = line.split()
        while words:
            what = words.pop(0)
            if what in ("c", "cc", "r"):
                self.x("mousemove", words.pop(0), words.pop(0))
                time.sleep(0.15)
                self.x("click", "--repeat", len(what), "--delay", 60, 3 if what == "r" else 1)
                time.sleep(0.3)
            elif what == "d":
                x1, y1, x2, y2 = (int(words.pop(0)) for _ in range(4))
                self.x("mousemove", x1, y1, "mousedown", 1)
                for i in range(1, 11):
                    self.x("mousemove", x1 + (x2 - x1) * i // 10, y1 + (y2 - y1) * i // 10)
                    time.sleep(0.03)
                self.x("mouseup", 1)
            elif what == "s":
                self.x("mousemove", words.pop(0), words.pop(0))
                n = int(words.pop(0))
                self.x("click", "--repeat", abs(n), "--delay", 40, 5 if n > 0 else 4)
                time.sleep(0.2)
            elif what == "k":
                self.x("key", words.pop(0))
                time.sleep(0.25)
            elif what == "t":
                self.x("type", "--delay", 30, words.pop(0).replace("_", " "))
            elif what == "z":
                self.x("windowsize", self.window, words.pop(0), words.pop(0))
                time.sleep(0.5)
            elif what == "w":
                time.sleep(float(words.pop(0)))
            else:
                sys.exit(f"What's “{what}” in: {line}")
        time.sleep(0.5)
        self.shots.append(subprocess.Popen(["import", "-window", self.window, os.path.join(self.env["LP_SHOTS"], f"{tour}-{self.stops:02d}-{name}.png")], env=self.env))
        time.sleep(0.15)  # the picture is taken first, then packed while the tour goes on
        self.stops += 1


def compare(a, b):
    from PIL import Image, ImageChops
    names = sorted(n for n in set(os.listdir(a)) | set(os.listdir(b)) if n.endswith(".png"))
    worst = 0
    for n in names:
        pa, pb = os.path.join(a, n), os.path.join(b, n)
        if not (os.path.exists(pa) and os.path.exists(pb)):
            print(f"{n}: only in one")
            continue
        diff = ImageChops.difference(Image.open(pa).convert("RGB"), Image.open(pb).convert("RGB")).convert("L").point(lambda v: 255 if v > 12 else 0)
        box = diff.getbbox()
        if box:
            worst += 1
            print(f"{n}: {sum(diff.histogram()[255:])} pixels differ, inside {box}")
    print(f"{len(names)} pictures, {worst} differ")


if __name__ == "__main__":
    if sys.argv[1:2] == ["compare"]:
        compare(sys.argv[2], sys.argv[3])
    elif sys.argv[1:2] == ["run"]:
        option = lambda name: sys.argv[sys.argv.index(name) + 1] if name in sys.argv else None
        out, only = sys.argv[2], option("--only")
        if not option("--app"):
            subprocess.run("PATH=$HOME/.cargo/bin:$PATH cargo build -q", shell=True, cwd=os.path.join(HERE, "../../desktop-rs"), check=True)
        subprocess.run([sys.executable, os.path.join(HERE, "fake-library.py"), LIB], check=True)

        def go(number, name):
            tour = Tour(out, option("--app"), number)
            try:
                tour.open(name)
                for line in filter(None, map(str.strip, TOURS[name].splitlines())):
                    tour.stop(name, line)
            finally:
                tour.close()

        with ThreadPoolExecutor(len(TOURS)) as pool:
            list(pool.map(go, range(len(TOURS)), [t for t in TOURS if only in (None, t)]))
    else:
        sys.exit(__doc__)
