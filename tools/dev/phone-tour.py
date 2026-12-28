#!/usr/bin/env python3
"""Opens the real Android app on a made-up phone (Robolectric, no emulator needed), goes through every
screen and takes a picture of each, to see that a change to the code left them alone: tour before,
tour after, compare. The stops are in app/src/test/java/com/linkedplayer/app/PhoneTour.kt.

  phone-tour.py run OUT [--only Songs|Lists|Tabs|Playing|Dark|New|Offline|Login|Auto|Cache]   about 3 minutes for all
  phone-tour.py compare OUT1 OUT2                                    lists the pictures that differ

Needs the Android SDK (ANDROID_HOME, /opt/android-sdk by default). What Gradle said is in OUT/log.txt."""
import importlib.util, os, subprocess, sys

HERE = os.path.dirname(os.path.abspath(__file__))
LIB = os.path.join(os.environ.get("XDG_CACHE_HOME", os.path.expanduser("~/.cache")), "linked-player-check/fake-library")


def run(out, only):
    out = os.path.abspath(out)
    os.makedirs(out, exist_ok=True)
    if not only:
        for old in os.listdir(out):
            if old.endswith(".png"):
                os.remove(os.path.join(out, old))
    subprocess.run([sys.executable, os.path.join(HERE, "fake-library.py"), LIB], check=True)
    env = {"ANDROID_HOME": "/opt/android-sdk", **os.environ}
    with open(os.path.join(out, "log.txt"), "w") as log:
        code = subprocess.run(["./gradlew", "--console=plain", ":app:testDebugUnitTest", "--rerun", f"-Ptour={only or 'all'}",
                               f"-Dtour.out={out}", f"-Dtour.library={LIB}"], cwd=os.path.join(HERE, "../.."), env=env, stdout=log, stderr=log).returncode
    lines = open(os.path.join(out, "log.txt")).read().splitlines()
    missed = [l.strip()[:300] for l in lines if "MISSED" in l]
    print("\n".join(missed + [l[:300] for l in lines if l.startswith("e: ") or "FAILED" in l]))
    print(f"{sum('    shot ' in l for l in lines)} pictures in {out}, {len(missed)} stops missed")
    sys.exit(code or bool(missed))


if __name__ == "__main__":
    if sys.argv[1:2] == ["compare"]:
        spec = importlib.util.spec_from_file_location("windows_tour", os.path.join(HERE, "windows-tour.py"))
        tour = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(tour)
        tour.compare(sys.argv[2], sys.argv[3])
    elif sys.argv[1:2] == ["run"]:
        run(sys.argv[2], sys.argv[sys.argv.index("--only") + 1] if "--only" in sys.argv else None)
    else:
        sys.exit(__doc__)
