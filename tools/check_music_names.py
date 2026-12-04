#!/usr/bin/env python3
"""
Checks that music files follow the library's naming format:

    Lossless/Artist Name/Album Year - Album/Track Number - Track Name.flac
    Lossless/Radiohead/1997 - OK Computer/01 - Airbag.flac

Albums with more than one disc put the disc number first, on every track:

    Lossless/Pink Floyd/1979 - The Wall/1-01 - In the Flesh.flac
    Lossless/Pink Floyd/1979 - The Wall/2-01 - Hey You.flac

Two ways to run it, from the folder that holds "Lossless" (Navidrome's music folder):

    # Everything, as a spreadsheet (CSV: opens in Excel, Google Sheets, LibreOffice)
    python3 check_music_names.py /path/to/music -o ~/music-name-check.csv

    # Only albums added or changed since the last --changed run (what tools/check-music and
    # tools/watch-music run; see SERVER_SETUP.md -> "Checking new music automatically"). Prints
    # the problems, writes the spreadsheet only when there are some, and exits with 1 when there are.
    python3 check_music_names.py /path/to/music --changed -o ~/music-name-problems.csv

Only reads; nothing is renamed. Needs Python 3.8+ and nothing else.
"""
import argparse
import csv
import os
import re
import sys
import time
import urllib.request
from collections import defaultdict

AUDIO = {".flac", ".mp3", ".m4a", ".alac", ".aac", ".wav", ".aif", ".aiff", ".ogg", ".opus",
         ".wma", ".ape", ".wv", ".dsf", ".dff", ".mka"}
ROOT = "Lossless"
ALBUM = re.compile(r"^(\d{4}) - (\S.*)$")
# "01 - Title" or, on multi-disc albums, "1-01 - Title". The track number is two digits or more.
TRACK = re.compile(r"^(?:(\d{1,2})-)?(\d{1,3}) - (\S.*)$")

P_OUTSIDE = f"Not in the {ROOT} folder"
P_SHALLOW = "File isn't inside an Artist/Album folder"
P_ALBUM = "Album folder isn't “Year - Album”"
P_NAME = "File name isn't “Track Number - Track Name”"
P_DIGITS = "Track number isn't two digits (01, 02…), so songs sort wrong"
P_DISC_ON_SINGLE = "Disc number on a one-disc album (use “01 - Track Name”)"
P_DISC_MISSING = "Album has more than one disc but some tracks have no disc number (use “1-01 - Track Name”)"
P_DUPLICATE = "Two files with the same disc and track number"


def album_suggestion(name):
    """'OK Computer (1997)', '[1997] OK Computer', '1997 OK Computer', '1997-OK Computer' -> '1997 - OK Computer'."""
    for pattern in (r"^(?P<a>.+?)\s*[\(\[](?P<y>\d{4})[\)\]]$", r"^[\(\[](?P<y>\d{4})[\)\]]\s*-?\s*(?P<a>.+)$",
                    r"^(?P<y>\d{4})\s*[-–—.]?\s*(?P<a>.+)$"):
        m = re.match(pattern, name.strip())
        if m and m.group("a").strip(" -–—."):
            return f"{m.group('y')} - {m.group('a').strip(' -–—.')}"
    return ""


def track_suggestion(stem, multi_disc=None, disc=None):
    """'1. Airbag', '01 Airbag', '01-Airbag', '1 - Airbag' -> '01 - Airbag'; adds or drops the disc number."""
    m = re.match(r"^(?:(\d{1,2})[-.])?(\d{1,3})\s*[-–—._)]*\s*(?P<t>\D.*)$", stem.strip())
    if not m or not m.group("t").strip(" -–—._"):
        return ""
    d, num, title = m.group(1) or disc, int(m.group(2)), m.group("t").strip(" -–—._")
    if multi_disc is False:
        d = None
    return (f"{int(d)}-" if d else "") + f"{num:02d} - {title}"


def check_album(folder, files):
    """Problems in one album folder: {problem: [(file, suggested name)]}."""
    out = defaultdict(list)
    parsed = {}
    for f in files:
        m = TRACK.match(os.path.splitext(f)[0])
        if m:
            parsed[f] = m
    discs = {int(m.group(1)) for m in parsed.values() if m.group(1)}
    with_disc = [f for f, m in parsed.items() if m.group(1)]
    # More than one disc number in use: every track needs one. Only one disc: none should have it.
    multi = len(discs) > 1
    seen = {}
    for f in files:
        stem, ext = os.path.splitext(f)
        m = parsed.get(f)
        if not m:
            out[P_NAME].append((f, track_suggestion(stem, multi_disc=multi if with_disc else None)))
            continue
        if len(m.group(2)) < 2:
            out[P_DIGITS].append((f, track_suggestion(stem)))
        if with_disc and not multi and m.group(1):
            out[P_DISC_ON_SINGLE].append((f, track_suggestion(stem, multi_disc=False)))
        if multi and not m.group(1):
            out[P_DISC_MISSING].append((f, ""))
        key = (int(m.group(1) or 1), int(m.group(2)))
        if key in seen:
            out[P_DUPLICATE].append((f, f"same number as {seen[key]}"))
        else:
            seen[key] = f
    return out


def audio_files(root):
    """{folder relative to root: [file names]} for every music file."""
    folders = defaultdict(list)
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if not d.startswith("."))
        for f in sorted(filenames):
            if os.path.splitext(f)[1].lower() in AUDIO and not f.startswith("."):
                folders[os.path.relpath(dirpath, root)].append(f)
    return folders


def changed_since(root, folders, since):
    """Folders with a music file added, moved or changed after `since` (ctime: moves and copies count)."""
    out = set()
    for folder, files in folders.items():
        for f in files:
            try:
                st = os.stat(os.path.join(root, folder, f))
            except OSError:
                continue
            if max(st.st_ctime, st.st_mtime) > since:
                out.add(folder)
                break
    return out


def check(root, only=None):
    """{folder: {problem: [(file, suggestion)]}}, album folder suggestions, and how many files were checked."""
    problems = defaultdict(lambda: defaultdict(list))
    suggestions = {}
    total = 0
    for folder, files in sorted(audio_files(root).items()):
        if only is not None and folder not in only:
            continue
        total += len(files)
        parts = [] if folder == "." else folder.split(os.sep)
        if not parts or parts[0] != ROOT:
            problems[folder][P_OUTSIDE] = [(f, "") for f in files]
            continue
        if len(parts) < 3:
            problems[folder][P_SHALLOW] = [(f, "") for f in files]
            continue
        if len(parts) > 3:
            extra = "/".join(parts[3:])
            problems[folder][f"Extra folder inside the album ({extra}); put the files in the album folder"] = [(f, "") for f in files]
            continue
        album = parts[2]
        if not ALBUM.match(album):
            problems[folder][P_ALBUM] = [(f, "") for f in files]
            s = album_suggestion(album)
            if s:
                suggestions[folder] = s
        for problem, items in check_album(folder, files).items():
            problems[folder][problem].extend(items)
    return problems, suggestions, total


def write_spreadsheet(path, problems, suggestions):
    rows = []
    for folder in sorted(problems, key=str.lower):
        for problem, items in problems[folder].items():
            examples = []
            for f, s in items[:3]:
                ext = os.path.splitext(f)[1]
                hint = s if s.startswith("same number") else (f"{s}{ext}" if s and s != os.path.splitext(f)[0] else "")
                examples.append(f + (f"  →  {hint}" if hint else ""))
            parts = folder.split(os.sep)
            rows.append({
                "Folder": folder,
                "Artist": parts[1] if len(parts) > 1 and parts[0] == ROOT else "",
                "Problem": problem,
                "Files": len(items),
                "Examples (→ suggested name)": "\n".join(examples) + ("\n…" if len(items) > 3 else ""),
                "Suggested album folder": suggestions.get(folder, ""),
            })
    folder = os.path.dirname(os.path.abspath(path))
    os.makedirs(folder, exist_ok=True)
    with open(path, "w", newline="", encoding="utf-8-sig") as out:  # utf-8-sig so Excel reads accents
        w = csv.DictWriter(out, fieldnames=["Folder", "Artist", "Problem", "Files", "Examples (→ suggested name)", "Suggested album folder"])
        w.writeheader()
        w.writerows(rows)
    return sum(r["Files"] for r in rows)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("music", help="the folder that holds Lossless (Navidrome's music folder)")
    ap.add_argument("-o", "--output", default="music-name-check.csv", help="the spreadsheet to write (default: %(default)s)")
    ap.add_argument("--changed", action="store_true",
                    help="only check albums added or changed since the last --changed run")
    ap.add_argument("--notify", metavar="URL",
                    help="also send a short message there when problems are found, e.g. an ntfy topic "
                         "(https://ntfy.sh/your-secret-topic) to get it on your phone")
    ap.add_argument("--state", default=os.path.expanduser("~/.cache/linked-player/music-name-check.last"),
                    help="where --changed remembers its last run (default: %(default)s)")
    args = ap.parse_args()
    if not os.path.isdir(args.music):
        sys.exit(f"Not a folder: {args.music}")

    only = None
    started = time.time()
    if args.changed:
        since, still_open = load_state(args.state)  # first run: since 0, so everything is checked once
        folders = audio_files(args.music)
        # New or changed albums, plus the ones that still had problems last time (until they're fixed).
        only = changed_since(args.music, folders, since) | (still_open & set(folders))
        if not only:
            print("No new or changed music since the last check.")
            save_state(args.state, started, set())
            return 0

    problems, suggestions, total = check(args.music, only)
    if args.changed:
        save_state(args.state, started, set(problems))
        if not problems:
            print(f"Checked {total} music file{'s' if total != 1 else ''} in {len(only)} new or changed folder{'s' if len(only) != 1 else ''}: all follow the format.")
            if os.path.exists(args.output):
                os.remove(args.output)  # nothing left to fix
            return 0
        for folder in sorted(problems, key=str.lower):
            for problem, items in problems[folder].items():
                print(f"{folder}: {problem} ({len(items)} file{'s' if len(items) != 1 else ''})")

    bad = write_spreadsheet(args.output, problems, suggestions)
    scope = "new, changed or still-flagged music files" if args.changed else "music files"
    n = len(problems)
    summary = (f"{n} folder{'s' if n != 1 else ''} {'have' if n != 1 else 'has'} "
               f"{bad} file{'s' if bad != 1 else ''} that {'don’t' if bad != 1 else 'doesn’t'} follow the format.")
    print(f"Checked {total} {scope}: {summary}")
    print(f"Spreadsheet: {os.path.abspath(args.output)}")
    if args.notify and problems:
        names = sorted(problems, key=str.lower)
        lines = [summary] + ["• " + f for f in names[:8]] + (["…"] if len(names) > 8 else []) + [f"Details: {os.path.abspath(args.output)}"]
        notify(args.notify, "\n".join(lines))
    return 1 if args.changed and problems else 0


def notify(url, text):
    """POSTs the message (plain text, the way ntfy takes it). A failure only prints a note."""
    try:
        req = urllib.request.Request(url, data=text.encode("utf-8"), method="POST",
                                     headers={"Title": "Music file names", "Tags": "musical_note"})
        urllib.request.urlopen(req, timeout=15).read()
    except Exception as e:  # noqa: BLE001 - never let the notice break the check
        print(f"Couldn't send the notification: {e}")


def load_state(path):
    """(time of the last --changed run, folders that still had problems then)."""
    try:
        with open(path, encoding="utf-8") as f:
            lines = f.read().splitlines()
        return float(lines[0]), {l for l in lines[1:] if l}
    except (OSError, ValueError, IndexError):
        return 0.0, set()


def save_state(path, when, still_open):
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join([str(when)] + sorted(still_open)) + "\n")


if __name__ == "__main__":
    sys.exit(main())
