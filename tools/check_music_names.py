#!/usr/bin/env python3
r"""
Checks that music files follow the library's naming format:

    Lossless/Artist Name/Album Year - Album/Track Number - Track Name.flac
    Lossless/Radiohead/1997 - OK Computer/01 - Airbag.flac

Albums with more than one disc put the disc number first, on every track:

    Lossless/Pink Floyd/1979 - The Wall/1-01 - In the Flesh.flac
    Lossless/Pink Floyd/1979 - The Wall/2-01 - Hey You.flac

Point it at the folder that holds "Lossless" (Navidrome's music folder) or at the Lossless folder
itself; on a PC that's usually something like D:\Music\Lossless. Any folder with Artist folders
directly inside works too, whatever it's called.

    # On a PC: a report that opens in your browser (tools/windows/Check music on this PC.bat does this)
    python check_music_names.py "D:\Music\Lossless" --html "Music check.html" --open


    # Everything, as a spreadsheet (CSV: opens in Excel, Google Sheets, LibreOffice)
    python3 check_music_names.py /path/to/music -o ~/music-name-check.csv

    # Only albums added or changed since the last --changed run (what tools/check-music and
    # tools/watch-music run; see docs/SERVER_SETUP.md -> "Checking new music automatically"). Prints
    # the problems, writes the spreadsheet only when there are some, and exits with 1 when there are.
    python3 check_music_names.py /path/to/music --changed -o ~/music-name-problems.csv

It also checks each album's cover art (a cover.jpg / folder.jpg in the folder or art inside the
files, at least 500 × 500) and that the tags match the names: artist, album, year, disc, track
number and title (music_tags.py reads them; keep it next to this script). Turn these off with
--no-art / --no-tags.

On its own it only reads; nothing is renamed. With --serve the report has buttons that rename files
and folders and fix tags (music_fix.py, next to this script; tag fixes need: pip install mutagen).
Needs Python 3.8+.
"""
import argparse
import csv
import os
import re
import sys
import html
import json
import time
import urllib.request
import webbrowser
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


def year_of(date):
    """The year in a date tag, whatever the order: 2023, 2023-10-18, 10-18-2023, 18/10/2023,
    2023.10.18, "Oct 18, 2023", 20231018. None when there's no four-digit year in it."""
    date = (date or "").strip()
    m = re.search(r"(?<!\d)(1[89]\d\d|2\d\d\d)(?!\d)", date)
    if m:
        return m.group(1)
    m = re.match(r"^((?:1[89]|20)\d\d)(?:0[1-9]|1[0-2])(?:[0-2]\d|3[01])$", date)  # 20231018
    return m.group(1) if m else None


def check_tags(artist_folder, album_folder, files, tags):
    """Tags that don't match the Artist/Year - Album/NN - Title names."""
    out = defaultdict(list)
    # A folder not named "Year - Album" is flagged already; compare with the name it should have.
    m = ALBUM.match(album_folder) or ALBUM.match(album_suggestion(album_folder))
    year, album = (m.group(1), m.group(2)) if m else (None, album_folder)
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
    tag_date = common("date")
    tag_year = year_of(tag_date)
    if year and tag_year and tag_year != year:
        out[P_TAG_YEAR].append((files[0], f"tag: {tag_date}"))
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


def check_album(folder, files, tag_discs=None):
    """Problems in one album folder: {problem: [(file, suggested name)]}. tag_discs ({file: disc
    number from its tag}) tells a two-disc album apart when only some names carry the disc."""
    out = defaultdict(list)
    tag_discs = {f: d for f, d in (tag_discs or {}).items() if d}
    parsed = {}
    for f in files:
        m = TRACK.match(os.path.splitext(f)[0])
        if m:
            parsed[f] = m
    discs = {int(m.group(1)) for m in parsed.values() if m.group(1)} | set(tag_discs.values())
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
            out[P_DISC_MISSING].append((f, f"{tag_discs[f]}-{stem}" if f in tag_discs else ""))
        key = (int(m.group(1) or tag_discs.get(f) or 1), int(m.group(2)))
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


def library_root(music):
    """The folder the Artist folders are in. Given the folder that holds Lossless (as on the server),
    that's its Lossless folder; given Lossless itself, or a folder without one (a PC's music folder
    with the artists right inside, whatever it's called), it's the folder given."""
    music = os.path.abspath(music)
    if os.path.basename(music.rstrip("\\/")).lower() != ROOT.lower():
        inside = os.path.join(music, ROOT)
        if os.path.isdir(inside):
            return inside
    return music


def album_parts(root, lib, folder):
    """A folder (relative to root) as [Artist, Album, ...] inside the library, or None if outside it."""
    rel = os.path.relpath(os.path.join(root, folder), lib)
    if rel == ".":
        return []
    parts = rel.split(os.sep)
    return None if parts[0] == os.pardir else parts


def check_folder(root, lib, folder, files, art=True, tags=True):
    """Problems in one folder of music files: ({problem: [(file, suggestion)]}, suggested album folder name)."""
    out = defaultdict(list)
    parts = album_parts(root, lib, folder)
    if parts is None:
        out[f"Not in the {os.path.basename(lib)} folder"] = [(f, "") for f in files]
        return out, ""
    if len(parts) < 2:
        out[P_SHALLOW] = [(f, "") for f in files]
        return out, ""
    if len(parts) > 2:
        extra = "/".join(parts[2:])
        out[f"Extra folder inside the album ({extra}); put the files in the album folder"] = [(f, "") for f in files]
        return out, ""
    suggestion = ""
    if not ALBUM.match(parts[1]):
        out[P_ALBUM] = [(f, "") for f in files]
        suggestion = album_suggestion(parts[1])
    read = {f: music_tags.read_tags(os.path.join(root, folder, f)) for f in files} if (art or tags) else {}
    discs = {f: first_number(t.get("disc")) for f, t in read.items()} if tags else None
    for problem, items in check_album(folder, files, discs).items():
        out[problem].extend(items)
    if art or tags:
        for problem, items in (check_art(root, folder, files, read) if art else {}).items():
            out[problem].extend(items)
        for problem, items in (check_tags(parts[0], parts[1], files, read) if tags else {}).items():
            out[problem].extend(items)
    return out, suggestion


def check(root, only=None, art=True, tags=True, progress=None):
    """{folder: {problem: [(file, suggestion)]}}, album folder suggestions, how many files and folders
    were checked. Folders are relative to root. progress(done, total) is called as folders are checked."""
    problems = {}
    suggestions = {}
    total = 0
    lib = library_root(root)
    todo = [(folder, files) for folder, files in sorted(audio_files(root).items())
            if only is None or folder in only]
    for done, (folder, files) in enumerate(todo, 1):
        if progress:
            progress(done, len(todo))
        total += len(files)
        found, suggestion = check_folder(root, lib, folder, files, art, tags)
        if found:
            problems[folder] = found
        if suggestion:
            suggestions[folder] = suggestion
    return problems, suggestions, total, len(todo)


def hint_for(f, s):
    """What to show after a file: the suggested name (with its extension) or what the tag/art says."""
    if s.startswith(("same number", "tag: ", "art: ")):
        return s
    return f"{s}{os.path.splitext(f)[1]}" if s and s != os.path.splitext(f)[0] else ""


def artist_of(root, folder):
    parts = album_parts(root, library_root(root), folder)
    return parts[0] if parts and len(parts) > 1 else ""


def write_spreadsheet(path, problems, suggestions, root="."):
    rows = []
    for folder in sorted(problems, key=str.lower):
        for problem, items in problems[folder].items():
            examples = []
            for f, s in items[:3]:
                hint = hint_for(f, s)
                examples.append(f + (f"  →  {hint}" if hint else ""))
            rows.append({
                "Folder": folder,
                "Artist": artist_of(root, folder),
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
    ap.add_argument("music", help="the folder that holds Lossless (Navidrome's music folder), or the Lossless folder itself")
    ap.add_argument("-o", "--output", default="music-name-check.csv", help="the spreadsheet to write (default: %(default)s)")
    ap.add_argument("--html", metavar="FILE", help="also write a report you can open in a browser")
    ap.add_argument("--open", action="store_true", help="open the --html report when done")
    ap.add_argument("--no-csv", action="store_true", help="don't write the spreadsheet (with --html)")
    ap.add_argument("--serve", action="store_true",
                    help="open the report in the browser with Rename and Fix buttons, and keep running while "
                         "you use them (needs music_fix.py next to this script; tag fixes need mutagen)")
    ap.add_argument("--log", metavar="FILE", default="music-check-changes.txt",
                    help="with --serve: where to write what was renamed or retagged (default: %(default)s)")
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

    lib = library_root(args.music)
    print(f"Checking {lib}")
    progress = None
    if sys.stdout.isatty():
        def progress(done, of):
            if done == of or done % 10 == 0:
                print(f"\r  {done} of {of} folders", end="\n" if done == of else "", flush=True)
    if args.serve:
        import music_fix
        library = music_fix.Library(args.music, art=not args.no_art, tags=not args.no_tags,
                                    log_path=os.path.abspath(args.log), progress=progress)
        n = len(library.entries)
        print(f"Checked {plural(library.files, 'music file')}: {plural(n, 'folder')} to fix.")
        music_fix.serve(library)
        return 0
    problems, suggestions, total, albums = check(args.music, only, art=not args.no_art, tags=not args.no_tags,
                                         progress=progress)
    if args.html:
        write_html(args.html, problems, suggestions, args.music, total, albums, args.changed)
        print(f"Report: {os.path.abspath(args.html)}")
        if args.open:
            webbrowser.open(pathlib_uri(args.html))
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

    bad = sum(len(items) for p in problems.values() for items in p.values())
    if not (args.no_csv and args.html):
        write_spreadsheet(args.output, problems, suggestions, args.music)
    scope = "new, changed or still-flagged music files" if args.changed else "music files"
    n = len(problems)
    summary = (f"{n} folder{'s' if n != 1 else ''} {'have' if n != 1 else 'has'} "
               f"{bad} problem{'s' if bad != 1 else ''} (names, cover art or tags).")
    print(f"Checked {total} {scope}: {summary}")
    if not (args.no_csv and args.html):
        print(f"Spreadsheet: {os.path.abspath(args.output)}")
    if args.notify and problems:
        names = sorted(problems, key=str.lower)
        lines = [summary] + ["• " + f for f in names[:8]] + (["…"] if len(names) > 8 else []) + [f"Details: {os.path.abspath(args.output)}"]
        notify(args.notify, "\n".join(lines))
    return 1 if args.changed and problems else 0


def plural(n, word):
    return f"{n} {word}{'' if n == 1 else 's'}"


def safe_name(text):
    """A tag value as a Windows file or folder name: "Re: Stacks" -> "Re - Stacks", "AC/DC" -> "AC-DC"."""
    t = text.replace(": ", " - ").replace(":", "-").replace("/", "-").replace("\\", "-")
    t = t.replace('"', "'")
    t = re.sub(r'[<>|?*\x00-\x1f]', "", t)
    return re.sub(r"\s+", " ", t).strip().rstrip(". ")


# What the report's buttons can do for each problem (only shown when check_music_names --serve runs it).
FIXES = {P_NAME: "rename", P_DIGITS: "rename", P_DISC_ON_SINGLE: "rename", P_DISC_MISSING: "rename",
         P_TAG_TRACK: "tag", P_TAG_DISC: "tag", P_TAG_TITLE: "title", P_TAG_MISSING: "missing",
         P_TAG_ARTIST: "albumtag", P_TAG_ALBUM: "albumtag", P_TAG_YEAR: "albumtag"}


def folder_entry(root, lib, folder, problems, suggestion):
    """One album folder as the report shows it."""
    parts = album_parts(root, lib, folder) or []
    album = parts[1] if len(parts) > 1 else ""
    m = ALBUM.match(album)
    year, name = (m.group(1), m.group(2)) if m else (None, album)
    out = []
    for problem, items in problems.items():
        p = {"text": problem, "kind": kind_of(problem), "files": [[f, hint_for(f, s)] for f, s in items]}
        fix = FIXES.get(problem) if len(parts) == 2 else None
        if fix:
            p["fix"] = fix
            tag = next((s[len("tag: "):] for _, s in items if s.startswith("tag: ")), "")
            if problem == P_TAG_ARTIST:
                p["fixTo"] = parts[0]
            elif problem == P_TAG_ALBUM:
                p["fixTo"] = name
                if year and tag and safe_name(tag):
                    p["folderTo"] = f"{year} - {safe_name(tag)}"
            elif problem == P_TAG_YEAR:
                p["fixTo"] = year
                if year and m and year_of(tag):
                    p["folderTo"] = f"{year_of(tag)} - {name}"
        out.append(p)
    return {
        "folder": folder.replace(os.sep, "/"),
        "path": os.path.normpath(os.path.join(os.path.abspath(root), folder)),
        "artist": parts[0] if len(parts) > 1 else "",
        "album": album or (parts[0] if parts else folder),
        "suggest": suggestion,
        "problems": out,
    }


def report_data(root, entries, files_checked, folders_checked, changed_only=False, live=False, undo=None):
    return {
        "library": library_root(root),
        "when": time.strftime("%Y-%m-%d %H:%M"),
        "files": files_checked,
        "folders": folders_checked,
        "changedOnly": changed_only,
        "live": live,
        "undo": undo,
        "list": entries,
    }


def render_html(data):
    return HTML_REPORT.replace("/*DATA*/null", json.dumps(data, ensure_ascii=False).replace("</", "<\\/"))


def kind_of(problem):
    """Which group a problem belongs to in the report: names, folders, art or tags."""
    if problem in (P_NO_ART, P_SMALL_ART, P_BIG_ART):
        return "art"
    if problem in (P_TAG_ARTIST, P_TAG_ALBUM, P_TAG_YEAR, P_TAG_TRACK, P_TAG_DISC, P_TAG_TITLE, P_TAG_MISSING):
        return "tags"
    if problem == P_SHALLOW or problem.startswith(("Not in the", "Extra folder")):
        return "folders"
    return "names"


def pathlib_uri(path):
    import pathlib
    return pathlib.Path(os.path.abspath(path)).as_uri()


def write_html(path, problems, suggestions, root, files_checked, folders_checked, changed_only=False):
    """A one-file report for the browser: totals, the problem types (click one to show only it),
    search, and every folder to fix with its files and suggested names."""
    lib = library_root(root)
    entries = [folder_entry(root, lib, f, problems[f], suggestions.get(f, "")) for f in sorted(problems, key=str.lower)]
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, "w", encoding="utf-8") as out:
        out.write(render_html(report_data(root, entries, files_checked, folders_checked, changed_only)))


HTML_REPORT = r"""<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Music check</title>
<style>
:root{color-scheme:light dark;--bg:#f2f2f7;--card:#fff;--ink:#1c1c1e;--mut:#6c6c70;--sep:#d8d8dc;--chip:#e5e5ea;
--names:#007aff;--folders:#ff9500;--art:#af52de;--tags:#ff2d55;--ok:#248a3d}
@media(prefers-color-scheme:dark){:root{--bg:#000;--card:#1c1c1e;--ink:#f2f2f7;--mut:#98989f;--sep:#38383a;--chip:#2c2c2e;
--names:#0a84ff;--folders:#ff9f0a;--art:#bf5af2;--tags:#ff375f;--ok:#30d158}}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.45 "Segoe UI",-apple-system,system-ui,sans-serif}
main{max-width:1000px;margin:0 auto;padding:28px 16px 60px}
h1{font-size:34px;margin:0;letter-spacing:-.02em}
code{font:13px Consolas,ui-monospace,monospace}
.where{color:var(--mut);margin:4px 0 20px;word-break:break-all}
.tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:12px;margin-bottom:18px}
.tile{background:var(--card);border-radius:14px;padding:14px 16px}
.tile b{display:block;font-size:28px;font-variant-numeric:tabular-nums}
.tile span{color:var(--mut);font-size:13px}
.ring{display:flex;align-items:center;gap:14px}
.ring svg{flex:none}
.bars{background:var(--card);border-radius:14px;padding:14px 16px;margin-bottom:14px}
.bars h2{font-size:15px;margin:0 0 8px}
.bar{display:grid;grid-template-columns:minmax(0,1fr) 3em;gap:10px;align-items:center;font-size:13.5px;padding:3px 0}
.bar .track{grid-column:1/3;height:6px;border-radius:3px;background:var(--chip);overflow:hidden}
.bar .track i{display:block;height:100%;border-radius:3px}
.bar span:nth-child(2){text-align:right;color:var(--mut);font-variant-numeric:tabular-nums}
.chips{display:flex;flex-wrap:wrap;gap:8px;margin:10px 0 4px}
.chip{border:0;border-radius:999px;padding:7px 13px;background:var(--chip);color:var(--ink);font:inherit;font-size:13.5px;cursor:pointer;display:flex;gap:7px;align-items:center;text-align:left}
.chip i{width:9px;height:9px;border-radius:50%;flex:none}
.chip[aria-pressed=true]{background:var(--ink);color:var(--bg)}
.chip small{opacity:.7}
input[type=search]{width:100%;font:inherit;padding:10px 14px;border-radius:10px;border:1px solid var(--sep);background:var(--card);color:var(--ink)}
.artist{font-size:20px;margin:26px 0 8px}
.album{background:var(--card);border-radius:14px;margin-bottom:12px;overflow:hidden}
.album>header{padding:12px 16px;display:flex;gap:6px 12px;align-items:baseline;flex-wrap:wrap;border-bottom:1px solid var(--sep)}
.album>header b{font-size:16px}
.album>header .path{color:var(--mut);font-size:12.5px;flex:1 1 100%;word-break:break-all}
.prob{padding:10px 16px 12px}
.prob+.prob{border-top:1px solid var(--sep)}
.ptitle{display:flex;gap:8px;align-items:flex-start;font-weight:600}
.ptitle i{width:10px;height:10px;border-radius:50%;margin-top:6px;flex:none}
.ptitle small{color:var(--mut);font-weight:400}
ul{list-style:none;margin:6px 0 0 18px;padding:0}
li{padding:3px 0;display:flex;flex-wrap:wrap;gap:4px 8px;align-items:center;font-size:14px}
.from,.to{word-break:break-all}
.to{color:var(--ok);font-weight:600}
.note{color:var(--mut)}
.copy{border:1px solid var(--sep);background:transparent;color:var(--mut);border-radius:6px;font:inherit;font-size:12px;padding:1px 7px;cursor:pointer}
.copy:hover{color:var(--ink)}
.more{border:0;background:none;color:var(--names);font:inherit;font-size:13.5px;cursor:pointer;padding:4px 0 0 18px}
.sugg{font-size:13.5px}
.allgood{background:var(--card);border-radius:14px;padding:40px 20px;text-align:center}
.allgood b{display:block;font-size:22px;margin:10px 0 4px}
.empty{color:var(--mut);padding:20px 0}
.legend{color:var(--mut);font-size:13px;margin-top:30px}
.fix{border:0;background:color-mix(in srgb,var(--names) 14%,transparent);color:var(--names);border-radius:7px;font:inherit;font-size:12.5px;font-weight:600;padding:3px 9px;cursor:pointer}
.fix:hover{background:color-mix(in srgb,var(--names) 24%,transparent)}
.fix.alt{background:transparent;border:1px solid var(--sep);color:var(--ink);font-weight:500}
.fix:disabled{opacity:.45;cursor:default}
.pactions{display:flex;flex-wrap:wrap;gap:6px;margin:6px 0 0 18px}
.head{display:flex;justify-content:space-between;align-items:flex-start;gap:12px;flex-wrap:wrap}
.toast{position:fixed;left:50%;bottom:20px;transform:translateX(-50%);background:var(--ink);color:var(--bg);border-radius:12px;padding:10px 12px 10px 16px;display:flex;gap:14px;align-items:center;font-size:14px;max-width:calc(100% - 32px);box-shadow:0 8px 24px rgba(0,0,0,.25)}
.toast.err{background:var(--tags);color:#fff}
.toast button{border:0;border-radius:8px;padding:5px 11px;font:inherit;font-weight:600;cursor:pointer;background:color-mix(in srgb,var(--bg) 22%,transparent);color:inherit}
.toast[hidden]{display:none}
.fadeout{opacity:0;transition:opacity .25s}
</style></head><body><main>
<div class="head"><h1>Music check</h1><button class="fix alt" id="again" hidden>Check again</button></div>
<p class="where" id="where"></p>
<div class="tiles" id="tiles"></div>
<div id="controls"></div>
<div id="out"></div>
<p class="legend" id="legend"></p>
</main>
<div class="toast" id="toast" role="status" hidden><span id="tmsg"></span><button id="tundo" hidden>Undo</button><button id="tclose" aria-label="Close">✕</button></div>
<script>
let D=/*DATA*/null;
const KINDS={names:"File and folder names",folders:"Folders in the wrong place",art:"Cover art",tags:"Tags"};
const esc=s=>String(s).replace(/[&<>"]/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;"}[c]));
const plural=(n,w)=>n.toLocaleString()+" "+w+(n==1?"":"s");
const $=id=>document.getElementById(id);
const isNote=h=>/^(same number|tag: |art: )/.test(h);
let only=null, busy=false;
const SHOW=6, opened=new Set();
$("legend").innerHTML=(D.live?"Renames stay inside the album's folder and never replace another file. Every change can be undone here and is written to the changes log.":
  "This only reads your files: nothing was renamed. Fix what's listed, then run the check again.")+
  " The format is <code>Artist\\Year - Album\\01 - Title.flac</code>; albums with more than one disc use <code>1-01 - Title</code> on every track.";
if(D.live)$("again").hidden=false;

function render(){
  $("where").textContent=D.library+" · "+D.when+(D.changedOnly?" · new or changed albums only":"");
  const bad=D.list.length, good=Math.max(D.folders-bad,0), pct=D.folders?Math.floor(good*100/D.folders):100;
  const fileCount=D.list.reduce((a,f)=>a+f.problems.reduce((b,p)=>b+p.files.length,0),0);
  const C=2*Math.PI*22;
  $("tiles").innerHTML=`
  <div class="tile ring"><svg width="56" height="56" viewBox="0 0 56 56" aria-hidden="true"><circle cx="28" cy="28" r="22" fill="none" stroke="var(--chip)" stroke-width="7"/>
  ${pct?`<circle cx="28" cy="28" r="22" fill="none" stroke="var(--ok)" stroke-width="7" stroke-linecap="round" stroke-dasharray="${C*pct/100} ${C}" transform="rotate(-90 28 28)"/>`:""}</svg>
  <div><b>${pct}%</b><span>of album folders are right</span></div></div>
  <div class="tile"><b>${D.folders.toLocaleString()}</b><span>folders checked (${plural(D.files,"song")})</span></div>
  <div class="tile"><b style="color:${bad?"var(--tags)":"var(--ok)"}">${bad.toLocaleString()}</b><span>${bad==1?"folder needs":"folders need"} fixing</span></div>
  <div class="tile"><b>${fileCount.toLocaleString()}</b><span>${fileCount==1?"file to look at":"files to look at"}</span></div>`;
  if(!bad){
    $("controls").innerHTML="";
    $("out").innerHTML=`<div class="allgood"><svg width="64" height="64" viewBox="0 0 24 24" fill="var(--ok)" aria-hidden="true"><path d="M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm-1.2 14.2-4-4 1.4-1.4 2.6 2.6 5.6-5.6 1.4 1.4z"/></svg><b>Everything follows the format</b><span class="note">Names, cover art and tags all look right.</span></div>`;
    return;
  }
  const types=new Map(), kinds={};
  for(const f of D.list){const seen=new Set();for(const p of f.problems){const t=types.get(p.text)||{kind:p.kind,folders:0};t.folders++;types.set(p.text,t);
    if(!seen.has(p.kind)){seen.add(p.kind);kinds[p.kind]=(kinds[p.kind]||0)+1}}}
  if(only!==null&&!types.has(only))only=null;
  const order=Object.keys(KINDS);
  const sorted=[...types].sort((a,b)=>order.indexOf(a[1].kind)-order.indexOf(b[1].kind)||b[1].folders-a[1].folders);
  if(!$("q")){
    $("controls").innerHTML=`<div class="bars" id="bars"></div>
    <input type="search" id="q" placeholder="Search artists, albums and files" aria-label="Search">
    <div class="chips" id="chips"></div>`;
    $("q").addEventListener("input",drawList);
    $("chips").addEventListener("click",e=>{const b=e.target.closest(".chip");if(!b)return;only=b.dataset.t||null;render()});
  }
  $("bars").innerHTML=`<h2>What needs fixing</h2>${order.filter(k=>kinds[k]).map(k=>`<div class="bar"><span>${KINDS[k]}</span><span>${kinds[k]}</span>
    <div class="track"><i style="width:${Math.max(2,kinds[k]*100/bad)}%;background:var(--${k})"></i></div></div>`).join("")}`;
  $("chips").innerHTML=`<button class="chip" data-t="" aria-pressed="${only===null}">All <small>${bad}</small></button>`+
    sorted.map(([t,v])=>`<button class="chip" data-t="${esc(t)}" aria-pressed="${only===t}" title="${esc(KINDS[v.kind])}"><i style="background:var(--${v.kind})"></i>${esc(t)} <small>${v.folders}</small></button>`).join("");
  drawList();
}

function btn(label,req,alt){
  return D.live?`<button class="fix${alt?" alt":""}" data-req="${esc(JSON.stringify(req))}">${esc(label)}</button>`:"";
}
function fileRow(f,p,n,h){
  const base={folder:f.folder,problem:p.text,file:n};
  let extra="";
  if(p.fix=="tag")extra=btn("Use the file name",{...base,action:"tag-name"});
  if(p.fix=="title")extra=btn("Use the file name",{...base,action:"tag-name"})+btn("Rename to the tag",{...base,action:"name-tag"},1);
  if(p.fix=="missing")extra=btn("Fill in from the names",{...base,action:"tag-name"});
  if(!h)return `<li><span class="from">${esc(n)}</span>${extra}</li>`;
  if(isNote(h)){
    const say=h.startsWith("tag: ")?"the tag says "+h.slice(5):h.startsWith("art: ")?h.slice(5):h;
    return `<li><span class="from">${esc(n)}</span><span class="note">(${esc(say)})</span>${extra}</li>`;
  }
  return `<li><span class="from">${esc(n)}</span><span class="note">→</span><span class="to">${esc(h)}</span>`+
    (p.fix=="rename"?btn("Rename",{...base,action:"rename"}):"")+`<button class="copy" data-c="${esc(h)}">Copy</button></li>`;
}
function problemActions(f,p){
  if(!D.live||!p.fix)return "";
  const base={folder:f.folder,problem:p.text};
  const b=[];
  const named=p.files.filter(([n,h])=>h&&!isNote(h)).length;
  if(p.fix=="rename"&&named>1)b.push(btn(`Rename all ${named}`,{...base,action:"rename"}));
  if((p.fix=="tag"||p.fix=="missing")&&p.files.length>1)b.push(btn(`Fix all ${p.files.length}`,{...base,action:"tag-name"}));
  if(p.fix=="title"&&p.files.length>1){b.push(btn(`Use the file names for all ${p.files.length}`,{...base,action:"tag-name"}));
    b.push(btn("Rename all to their tags",{...base,action:"name-tag"},1))}
  if(p.fix=="albumtag"){
    if(p.fixTo)b.push(btn(`Set the tags to “${p.fixTo}”`,{...base,action:"tag-name"}));
    if(p.folderTo)b.push(btn(`Rename the folder to “${p.folderTo}”`,{...base,action:"name-tag"},1));
  }
  return b.length?`<div class="pactions">${b.join("")}</div>`:"";
}
function drawList(){
  const t=$("q").value.trim().toLowerCase();
  let html="",last=null,shown=0;
  for(const f of D.list){
    const probs=f.problems.filter(p=>only===null||p.text===only);
    if(!probs.length)continue;
    if(t&&!(f.folder.toLowerCase().includes(t)||probs.some(p=>p.files.some(([n])=>n.toLowerCase().includes(t)))))continue;
    shown++;
    if(f.artist!==last){last=f.artist;html+=`<h2 class="artist">${esc(f.artist||"Not in an artist folder")}</h2>`}
    html+=`<section class="album" data-key="${esc(f.folder)}"><header><b>${esc(f.album)}</b>${f.suggest?`<span class="sugg"><span class="note">rename to</span> <span class="to">${esc(f.suggest)}</span> ${btn("Rename folder",{folder:f.folder,action:"rename-folder"})}<button class="copy" data-c="${esc(f.suggest)}">Copy</button></span>`:""}
    <span class="path">${esc(f.path)} <button class="copy" data-c="${esc(f.path)}">Copy path</button></span></header>`+
    probs.map(p=>{const id=f.folder+"|"+p.text, all=opened.has(id)||p.files.length<=SHOW;
      return `<div class="prob"><div class="ptitle"><i style="background:var(--${p.kind})"></i><span>${esc(p.text)} <small>${plural(p.files.length,"file")}</small></span></div>
      <ul>${(all?p.files:p.files.slice(0,SHOW)).map(([n,h])=>fileRow(f,p,n,h)).join("")}</ul>${all?"":`<button class="more" data-id="${esc(id)}">Show ${p.files.length-SHOW} more</button>`}${problemActions(f,p)}</div>`}).join("")+`</section>`;
  }
  $("out").innerHTML=shown?html:`<p class="empty">Nothing matches.</p>`;
}

let toastTimer;
function toast(msg,err,undo){
  $("tmsg").textContent=msg;$("toast").classList.toggle("err",!!err);$("tundo").hidden=!undo;$("toast").hidden=false;
  clearTimeout(toastTimer);if(!undo)toastTimer=setTimeout(()=>$("toast").hidden=true,err?9000:4000);
}
async function call(path,body){
  if(busy)return null;busy=true;document.querySelectorAll(".fix").forEach(b=>b.disabled=true);
  try{
    const r=await fetch(path,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({...body,token:D.token})});
    const j=await r.json();
    if(!j.ok){toast(j.message,true);return null}
    return j;
  }catch(e){toast("The check has stopped. Open it again (Music Tools, or “Check music on this PC”) to keep fixing.",true);return null}
  finally{busy=false;document.querySelectorAll(".fix").forEach(b=>b.disabled=false)}
}
function applyUpdates(j){
  for(const u of j.updates){
    const i=D.list.findIndex(f=>f.folder===u.key);
    if(i>=0)D.list.splice(i,1);
  }
  for(const u of j.updates){
    if(!u.entry)continue;
    const i=D.list.findIndex(f=>f.folder===u.entry.folder);
    if(i>=0)D.list[i]=u.entry;
    else{
      const k=u.entry.folder.toLowerCase();
      let at=D.list.findIndex(f=>f.folder.toLowerCase()>k);
      D.list.splice(at<0?D.list.length:at,0,u.entry);
    }
  }
  D.undo=j.undo;render();
  $("tundo").textContent=j.message.startsWith("Undid")?"Undo more":"Undo";
  $("tundo").title=j.undo?"Undo: "+j.undo:"";
  toast(j.message+(j.updates.some(u=>u.entry)?"":" · the album is all right now"),false,!!j.undo);
}
document.addEventListener("click",async e=>{
  const c=e.target.closest(".copy");
  if(c){navigator.clipboard.writeText(c.dataset.c).then(()=>{const o=c.textContent;c.textContent="Copied";setTimeout(()=>c.textContent=o,1200)});return}
  const m=e.target.closest(".more");
  if(m){opened.add(m.dataset.id);drawList();return}
  const b=e.target.closest(".fix[data-req]");
  if(b){const j=await call("/api/fix",JSON.parse(b.dataset.req));if(j)applyUpdates(j);return}
});
$("tundo").addEventListener("click",async()=>{const j=await call("/api/undo",{});if(j)applyUpdates(j)});
$("tclose").addEventListener("click",()=>$("toast").hidden=true);
$("again").addEventListener("click",async()=>{
  const b=$("again");b.textContent="Checking…";
  const j=await call("/api/recheck",{});b.textContent="Check again";
  if(j){const tok=D.token;D=j.data;D.token=tok;render();toast("Checked everything again.")}
});
render();
</script></body></html>
"""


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
