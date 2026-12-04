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

It also checks each album's cover art (a cover.jpg / folder.jpg in the folder or art inside the
files, at least 500 × 500) and that the tags match the names: artist, album, year, disc, track
number and title (music_tags.py reads them; keep it next to this script). Turn these off with
--no-art / --no-tags.

Only reads; nothing is renamed. Needs Python 3.8+ and nothing else.
"""
import argparse
import csv
import os
import re
import sys
import time
import urllib.request
import unicodedata
from collections import Counter, defaultdict

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import music_tags  # noqa: E402  (next to this script)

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

COVER_NAMES = ("cover", "folder", "front", "album", "albumart", "albumartsmall")
COVER_TYPES = (".jpg", ".jpeg", ".png")
MIN_ART = 500        # px; smaller looks blurry on a phone's Now Playing
MAX_ART_BYTES = 8 << 20  # a picture this big inside every file wastes space and slows loading
P_NO_ART = "No cover art (no cover.jpg in the folder and none inside the files)"
P_SMALL_ART = f"Cover art is smaller than {MIN_ART} × {MIN_ART}, so it looks blurry"
P_BIG_ART = "Cover art inside the files is over 8 MB (each file carries a copy)"
P_TAG_ARTIST = "Album artist tag doesn't match the Artist folder"
P_TAG_ALBUM = "Album tag doesn't match the album folder"
P_TAG_YEAR = "Year tag doesn't match the album folder"
P_TAG_TRACK = "Track number tag doesn't match the file name"
P_TAG_DISC = "Disc number tag doesn't match the file name"
P_TAG_TITLE = "Title tag doesn't match the file name"
P_TAG_MISSING = "Missing tags (artist, album or title)"


def norm(text):
    """For comparing a tag with a name: case, accents, spaces and punctuation ignored (file names
    can't hold / : ? * and the like, so those differ on purpose)."""
    t = unicodedata.normalize("NFKD", text or "").casefold().replace("&", "and")
    return "".join(c for c in t if c.isalnum())


def first_number(text):
    m = re.match(r"\s*(\d+)", text or "")
    return int(m.group(1)) if m else None


def check_art(root, folder, files, tags):
    """Problems with the album's cover: none, too small, or huge pictures inside every file."""
    out = defaultdict(list)
    path = os.path.join(root, folder)
    try:
        names = os.listdir(path)
    except OSError:
        names = []
    covers = [n for n in names if os.path.splitext(n)[0].lower() in COVER_NAMES and os.path.splitext(n)[1].lower() in COVER_TYPES]
    sizes = [music_tags.image_file_size(os.path.join(path, n)) for n in covers]
    sizes = [s for s in sizes if s]
    embedded = [t.get("_art") for t in tags.values() if t.get("_art")]
    if not covers and not embedded:
        out[P_NO_ART].append((files[0], ""))
        return out
    best = max([w * h for w, h in sizes] + [w * h for w, h, _ in embedded] + [0])
    known = sizes + [(w, h) for w, h, _ in embedded if w]
    if known and best < MIN_ART * MIN_ART:
        w, h = max(known, key=lambda x: x[0] * x[1])
        out[P_SMALL_ART].append((covers[0] if covers else files[0], f"art: {w} × {h}"))
    big = [f for f, t in tags.items() if t.get("_art") and t["_art"][2] > MAX_ART_BYTES]
    if big:
        mb = max(tags[f]["_art"][2] for f in big) >> 20
        out[P_BIG_ART].extend((f, f"art: {mb} MB") for f in big)
    return out


def check_tags(folder, files, tags):
    """Tags that don't match the Artist/Year - Album/NN - Title names."""
    out = defaultdict(list)
    parts = folder.split(os.sep)
    artist_folder = parts[1]
    m = ALBUM.match(parts[2])
    year, album = (m.group(1), m.group(2)) if m else (None, parts[2])
    readable = {f: t for f, t in tags.items() if any(k in t for k in ("title", "album", "artist"))}
    if not readable:
        return out
    # Album-wide tags: report once per album, with the value most files have.
    def common(key):
        values = [t.get(key, "") for t in readable.values() if t.get(key)]
        return Counter(values).most_common(1)[0][0] if values else ""
    album_artist = common("albumartist") or common("artist")
    if album_artist and norm(album_artist) != norm(artist_folder):
        out[P_TAG_ARTIST].append((files[0], f"tag: {album_artist}"))
    tag_album = common("album")
    if tag_album and norm(tag_album) != norm(album):
        out[P_TAG_ALBUM].append((files[0], f"tag: {tag_album}"))
    tag_year = common("date")[:4]
    if year and tag_year and tag_year != year:
        out[P_TAG_YEAR].append((files[0], f"tag: {tag_year}"))
    for f, t in readable.items():
        if not (t.get("title") and t.get("album") and (t.get("artist") or t.get("albumartist"))):
            out[P_TAG_MISSING].append((f, ""))
            continue
        name = TRACK.match(os.path.splitext(f)[0])
        if not name:
            continue  # the file name itself is already flagged
        track = first_number(t.get("track"))
        if track is not None and track != int(name.group(2)):
            out[P_TAG_TRACK].append((f, f"tag: {track}"))
        disc = first_number(t.get("disc"))
        if name.group(1) and disc is not None and disc != int(name.group(1)):
            out[P_TAG_DISC].append((f, f"tag: {disc}"))
        if norm(t["title"]) != norm(name.group(3)):
            out[P_TAG_TITLE].append((f, f"tag: {t['title']}"))
    return out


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


def check(root, only=None, art=True, tags=True):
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
        if art or tags:
            read = {f: music_tags.read_tags(os.path.join(root, folder, f)) for f in files}
            for problem, items in (check_art(root, folder, files, read) if art else {}).items():
                problems[folder][problem].extend(items)
            for problem, items in (check_tags(folder, files, read) if tags else {}).items():
                problems[folder][problem].extend(items)
    return problems, suggestions, total


def write_spreadsheet(path, problems, suggestions):
    rows = []
    for folder in sorted(problems, key=str.lower):
        for problem, items in problems[folder].items():
            examples = []
            for f, s in items[:3]:
                ext = os.path.splitext(f)[1]
                if s.startswith(("same number", "tag: ", "art: ")):
                    hint = s
                else:
                    hint = f"{s}{ext}" if s and s != os.path.splitext(f)[0] else ""
                examples.append(f + (f"  →  {hint}" if hint else ""))
            parts = folder.split(os.sep)
            rows.append({
                "Folder": folder,
                "Artist": parts[1] if len(parts) > 1 and parts[0] == ROOT else "",
                "Problem": problem,
                "Files": len(items),
                "Examples (→ suggested name or what the tag says)": "\n".join(examples) + ("\n…" if len(items) > 3 else ""),
                "Suggested album folder": suggestions.get(folder, ""),
            })
    folder = os.path.dirname(os.path.abspath(path))
    os.makedirs(folder, exist_ok=True)
    with open(path, "w", newline="", encoding="utf-8-sig") as out:  # utf-8-sig so Excel reads accents
        w = csv.DictWriter(out, fieldnames=["Folder", "Artist", "Problem", "Files", "Examples (→ suggested name or what the tag says)", "Suggested album folder"])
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
    ap.add_argument("--no-art", action="store_true", help="don't check cover art")
    ap.add_argument("--no-tags", action="store_true", help="don't check that the tags match the names")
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

    problems, suggestions, total = check(args.music, only, art=not args.no_art, tags=not args.no_tags)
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
               f"{bad} problem{'s' if bad != 1 else ''} (names, cover art or tags).")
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
