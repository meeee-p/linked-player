#!/usr/bin/env python3
"""What the iPhone app was doing when it was held up (GitHub's Mac, the ios-play job).

  holdups.py watch DIR           while the tests run: notes every 2 seconds what the app's threads do (`sample`)
  holdups.py show DIR test.log   after them: the main thread at each "Held up … at HH:MM:SS.s" the tests print
"""
import datetime
import pathlib
import re
import subprocess
import sys
import time

SECONDS = 2


def watch(folder):
    folder.mkdir(parents=True, exist_ok=True)
    while True:
        pid = subprocess.run(["pgrep", "-n", "-x", "LinkedPlayer"], capture_output=True, text=True).stdout.strip()
        if not pid:
            time.sleep(0.2)
            continue
        now = datetime.datetime.now(datetime.timezone.utc)
        subprocess.run(["sudo", "sample", pid, str(SECONDS), "10", "-mayDie", "-file", str(folder / f"{now.timestamp():.1f}.txt")],
                       capture_output=True)


def main_thread(text):
    """The main thread's part of a sample, without the frames that only pass the call on."""
    part = re.search(r"^ +\d+ Thread_\S+ +DispatchQueue_1: com\.apple\.main-thread.*?(?=^ +\d+ Thread_|^Total number)", text, re.M | re.S)
    return part.group(0).splitlines() if part else ["(no main thread in it)"]


def show(folder, log):
    samples = sorted((float(f.stem), f) for f in folder.glob("*.txt"))
    for seconds, clock in list(dict.fromkeys(re.findall(r"Held up ([\d.]+) s until (\d+\.\d)", log.read_text(errors="replace"))))[:6]:
        end = float(clock)
        begin = end - float(seconds)
        print(f"== held up {seconds} s until {datetime.datetime.fromtimestamp(end, datetime.timezone.utc):%H:%M:%S}")
        for start, file in samples:
            # A sample takes a moment to begin and to write down.
            if start < end and start + SECONDS + 0.5 > begin:
                print(f"-- the sample {start - begin:+.1f} s from its start")
                print("\n".join(line[:260] for line in main_thread(file.read_text(errors="replace"))[:90]))


if __name__ == "__main__":
    if sys.argv[1] == "watch":
        watch(pathlib.Path(sys.argv[2]))
    else:
        show(pathlib.Path(sys.argv[2]), pathlib.Path(sys.argv[3]))
