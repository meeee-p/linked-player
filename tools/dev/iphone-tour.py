#!/usr/bin/env python3
"""Opens the real iPhone app in a simulator on GitHub's Mac, goes through every screen and takes a picture
of each, to see that a change to the code left them alone: tour before, tour after, compare. The stops
are in ios/LinkedPlayerTour/Tour.swift.

  iphone-tour.py run OUT [--only Songs|Lists|Tabs|Playing|Dark] [--at COMMIT]   what's pushed on this branch, or the
                                                                  app as it was at an older commit; about 15 minutes
  iphone-tour.py fetch OUT RUN                                    the pictures of a run that was started before
  iphone-tour.py compare OUT1 OUT2                                lists the pictures that differ
  iphone-tour.py mac PART                                         the part that runs on the Mac (build-apk.yml)

The pictures come back in the Mac's log (its files can't be downloaded here), which anyone can read: the
library in them is made up."""
import base64, glob, importlib.util, io, json, os, plistlib, re, subprocess, sys, time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, "../..")
REPO = "repos/meeee-p/linked-player"
APP = "com.linkedplayer.app"
PORT = 4610


def seed(data):
    """The app's own files, as it finds them when it starts: links, playlists and plays of a made-up library."""
    now = int(time.time())
    s = lambda album, n: f"al-{album.replace(' ', '')}-{n}"
    orbit, lights, bloom, city, salt = "Orbit", "Northern Lights", "Late Bloom", "City Sleeps", "Salt & Honey"
    mix = [s(orbit, n) for n in (1, 2, 3, 4)] + [s(city, n) for n in (1, 2, 3, 4, 5)] + [s(bloom, n) for n in (2, 3, 4)] + ["missing-song-1"]
    ids = [s(a, n) for a, c in ((orbit, 5), (lights, 6), (bloom, 5), (salt, 6)) for n in range(1, c + 1)]
    plays = [{"song": ids[(i * i) % len(ids)], "start": now - 3600 - i * 7919, "length": 25} for i in range(400)][::-1]
    library = {
        "favorites": [s(orbit, 3), s(city, 2), s(lights, 4)], "favoriteAlbums": [s(orbit, 1)[:-2]], "favoriteArtists": ["kepler"],
        "groups": [
            {"id": "g1", "songIds": [s(orbit, n) for n in (2, 3, 4)], "color": -893634},
            {"id": "g2", "songIds": [s(lights, 1), s(lights, 2)], "name": "Opening"},
            {"id": "g3", "songIds": [s(city, 4), s(city, 5)]},
        ],
        "playlists": [
            {"id": "p1", "name": "Night Drive", "description": "For the road home.", "favorite": True, "songIds": mix,
             "groups": [{"id": "pg1", "songIds": mix[9:11], "color": -10511688}]},
            {"id": "p2", "name": "Empty One", "description": "", "favorite": False, "songIds": [], "groups": []},
        ],
        "plays": plays, "history": [{"song": p["song"], "at": p["start"] * 1000} for p in plays[-30:]], "historyClearedAt": 0,
    }
    files, settings = os.path.join(data, "Library/Application Support/LinkedPlayer"), os.path.join(data, "Library/Preferences")
    os.makedirs(files, exist_ok=True)
    os.makedirs(settings, exist_ok=True)
    json.dump(library, open(os.path.join(files, "library.json"), "w"))
    server = {"url": f"http://127.0.0.1:{PORT}", "user": "tour", "salt": "00", "token": "00"}
    plistlib.dump({"server": json.dumps(server).encode()}, open(os.path.join(settings, APP + ".plist"), "wb"))


def mac(part):
    part, _, commit = part.partition("@")
    phone, temp = os.environ["PHONE"], os.environ.get("RUNNER_TEMP", "/tmp")
    library, out, built = (os.path.join(temp, n) for n in ("library", "pictures", "built"))
    os.makedirs(out, exist_ok=True)
    say = lambda text: print(f"{time.strftime('%H:%M:%S')} {text}", flush=True)
    sim = lambda *a: subprocess.run(["xcrun", "simctl", *a], check=True, capture_output=True, text=True).stdout.strip()

    def xcode(*args):
        only = ["-only-testing:LinkedPlayerTour" + ("" if part == "all" else f"/Tour{part}")]
        with open("tour.log", "a") as log:
            code = subprocess.run(["xcodebuild", *args, "-project", "ios/LinkedPlayer.xcodeproj", "-scheme", "Tour", "-derivedDataPath", built,
                                   "-destination", f"id={phone}", *only, "CODE_SIGNING_ALLOWED=NO"],
                                  stdout=log, stderr=log, env=os.environ | {"TEST_RUNNER_TOUR_OUT": out}).returncode
        text = open("tour.log", errors="replace").read()
        print("\n".join(dict.fromkeys(l[:400] for l in text.splitlines() if re.search(r"error:|MISSED|\*\* ", l))), flush=True)
        return code

    if commit:  # the old app with today's tour
        subprocess.run(["git", "fetch", "--depth", "1", "origin", commit], check=True)
        subprocess.run(["git", "rm", "-rqf", "ios/LinkedPlayer"], check=True)
        subprocess.run(["git", "checkout", commit, "--", "ios/LinkedPlayer"], check=True)
        subprocess.run(["xcodegen", "generate"], cwd="ios", check=True)
    subprocess.run([sys.executable, os.path.join(HERE, "fake-library.py"), library], check=True)
    server = subprocess.Popen([sys.executable, os.path.join(HERE, "fake-server.py"), library, str(PORT)], stdout=open("server.log", "w"))
    if xcode("build-for-testing"):
        sys.exit(1)
    say("built")
    sim("bootstatus", phone)
    sim("status_bar", phone, "override", "--time", "9:41", "--batteryState", "charged", "--batteryLevel", "100", "--wifiBars", "3")
    sim("install", phone, os.path.join(built, "Build/Products/Debug-iphonesimulator/LinkedPlayer.app"))
    sim("privacy", phone, "grant", "media-library", APP)
    seed(sim("get_app_container", phone, APP, "data"))
    code = xcode("test-without-building")
    server.terminate()
    say("toured")
    for file in sorted(glob.glob(out + "/*.png")):
        small = file[:-4] + ".jpg"
        subprocess.run(["sips", "-Z", "1300", "-s", "format", "jpeg", "-s", "formatOptions", "70", file, "--out", small], check=True, capture_output=True)
        print(f"== picture {os.path.basename(small)}")
        text = base64.b64encode(open(small, "rb").read()).decode()
        print("\n".join("::" + text[i:i + 4000] for i in range(0, len(text), 4000)))
    log = glob.glob(os.path.join(sim("get_app_container", phone, APP, "data"), "Library/Application Support/LinkedPlayer/debug.log"))
    print("== the app's debug log\n" + "".join(open(f, errors="replace").read()[-20000:] for f in log), flush=True)
    for file in sorted(glob.glob(out + "/*.txt")):  # what was on the screen where a stop was missed
        print(f"== screen {os.path.basename(file)}")
        print("\n".join(l[:200] for l in open(file).read().splitlines() if "label:" in l or "identifier:" in l)[:8000])
    sys.exit(1 if code or "MISSED" in open("tour.log", errors="replace").read() else 0)


def gh(*args):
    for _ in range(5):
        r = subprocess.run(["gh", "api", *args], capture_output=True, text=True, errors="replace")
        if r.returncode == 0:
            return r.stdout
        time.sleep(5)
    sys.exit(r.stderr)


def run(out, part):
    branch = subprocess.run(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()
    newest = lambda: json.loads(gh(f"{REPO}/actions/workflows/build-apk.yml/runs?branch={branch}&event=workflow_dispatch&per_page=1"))["workflow_runs"][0]["id"]
    before = newest()
    gh("-X", "POST", f"{REPO}/actions/workflows/build-apk.yml/dispatches", "-f", f"ref={branch}", "-f", f"inputs[tour]={part}")
    while (started := newest()) == before:
        time.sleep(3)
    print("run", started, flush=True)
    fetch(out, started)


def fetch(out, number):
    from PIL import Image
    while True:
        while json.loads(gh(f"{REPO}/actions/runs/{number}"))["status"] != "completed":
            time.sleep(20)
        job = next(j for j in json.loads(gh(f"{REPO}/actions/runs/{number}/jobs"))["jobs"] if j["name"] == "ios-play")
        if job["conclusion"] != "cancelled" or job["steps"]:
            break
        print("GitHub had no Mac free: asking again", flush=True)
        gh("-X", "POST", f"{REPO}/actions/runs/{number}/rerun-failed-jobs")
        time.sleep(60)
    os.makedirs(out, exist_ok=True)
    lines = [re.sub(r"^\S+Z ", "", l) for l in gh(f"{REPO}/actions/jobs/{job['id']}/logs").splitlines()]
    name, pictures, said = None, {}, []
    for line in lines:
        if line.startswith("== picture "):
            name = line[11:].strip()
            pictures[name] = []
        elif line.startswith("::") and name:
            pictures[name].append(line[2:].strip())
        else:
            name = None
            said.append(line)
    open(os.path.join(out, "log.txt"), "w").write("\n".join(said))
    for name, text in pictures.items():
        Image.open(io.BytesIO(base64.b64decode("".join(text)))).save(os.path.join(out, name[:-4] + ".png"))
    print("\n".join(l[:300] for l in said if re.search(r"error:|MISSED|FAILED", l)))
    print(f"{len(pictures)} pictures in {out}: {job['conclusion']}")


if __name__ == "__main__":
    what, args = sys.argv[1] if len(sys.argv) > 1 else "", sys.argv[2:]
    if what == "run":
        option = lambda name: args[args.index(name) + 1] if name in args else ""
        run(args[0], (option("--only") or "all") + ("@" + option("--at") if "--at" in args else ""))
    elif what == "fetch":
        fetch(args[0], args[1])
    elif what == "mac":
        mac(args[0])
    elif what == "compare":
        spec = importlib.util.spec_from_file_location("windows_tour", os.path.join(HERE, "windows-tour.py"))
        tour = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(tour)
        tour.compare(*args)
    else:
        sys.exit(__doc__)
