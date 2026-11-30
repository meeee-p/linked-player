#!/usr/bin/env python3
"""
Checks that music files follow the library's naming format and writes a spreadsheet (CSV, opens
in Excel, Google Sheets or LibreOffice) listing every folder with files that don't:

    Lossless/Artist Name/Album Year - Album/Track Number - Track Name.flac
    e.g. Lossless/Radiohead/1997 - OK Computer/01 - Airbag.flac

Multi-disc albums may number tracks "1-01 - Track Name" (disc-track); that's accepted.

Run it on the server, pointing at the folder that holds "Lossless" (Navidrome's music folder):

    python3 check_music_names.py /path/to/music
    python3 check_music_names.py /path/to/music -o ~/music-name-check.csv

Only reads; nothing is renamed. Needs Python 3.8+ and nothing else.
"""
import argparse
import csv
import os
import re
import sys
from collections import defaultdict

AUDIO = {".flac", ".mp3", ".m4a", ".alac", ".aac", ".wav", ".aif", ".aiff", ".ogg", ".opus",
         ".wma", ".ape", ".wv", ".dsf", ".dff", ".mka"}
ROOT = "Lossless"
ALBUM = re.compile(r"^(\d{4}) - (.+)$")
TRACK = re.compile(r"^(?:(\d{1,2})-)?(\d{1,3}) - (.+)$")


def album_suggestion(name):
    """'OK Computer (1997)', '[1997] OK Computer', '1997 OK Computer', '1997-OK Computer' -> '1997 - OK Computer'."""
    for pattern in (r"^(?P<a>.+?)\s*[\(\[](?P<y>\d{4})[\)\]]$", r"^[\(\[](?P<y>\d{4})[\)\]]\s*-?\s*(?P<a>.+)$",
                    r"^(?P<y>\d{4})\s*[-–—.]?\s*(?P<a>.+)$"):
        m = re.match(pattern, name.strip())
        if m and m.group("a").strip():
            return f"{m.group('y')} - {m.group('a').strip(' -–—.')}"
    return ""


def track_suggestion(stem):
    """'1. Airbag', '01 Airbag', '01-Airbag', '01_Airbag', '1 - Airbag' -> '01 - Airbag'."""
    m = re.match(r"^(?:(\d{1,2})[-.])?(\d{1,3})\s*[-–—._)]*\s*(?P<t>\D.*)$", stem.strip())
    if not m or not m.group("t").strip():
        return ""
    disc, num, title = m.group(1), int(m.group(2)), m.group("t").strip(" -–—._")
    return (f"{disc}-" if disc else "") + f"{num:02d} - {title}"


def check(root):
    """{folder: {problem: [files]}} and {folder: suggestion}."""
    problems = defaultdict(lambda: defaultdict(list))
    suggestions = {}
    total = 0
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames.sort()
        for f in sorted(filenames):
            stem, ext = os.path.splitext(f)
            if ext.lower() not in AUDIO:
                continue
            total += 1
            rel = os.path.relpath(os.path.join(dirpath, f), root)
            parts = rel.split(os.sep)
            folder = os.path.dirname(rel)
            if parts[0] != ROOT:
                problems[folder][f"Not in the {ROOT} folder"].append(f)
                continue
            if len(parts) < 4:
                problems[folder]["File isn't inside an Artist/Album folder"].append(f)
                continue
            if len(parts) > 4:
                extra = "/".join(parts[3:-1])
                problems[folder][f"Extra folder inside the album ({extra}); put the files in the album folder"].append(f)
                continue
            album = parts[2]
            if not ALBUM.match(album):
                problems[folder]["Album folder isn't “Year - Album”"].append(f)
                s = album_suggestion(album)
                if s:
                    suggestions[folder] = s
            m = TRACK.match(stem)
            if not m:
                problems[folder]["File name isn't “Track Number - Track Name”"].append(f)
            elif len(m.group(2)) < 2:
                problems[folder]["Track number isn't two digits (01, 02…), so songs sort wrong"].append(f)
    return problems, suggestions, total


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("music", help="the folder that holds Lossless (Navidrome's music folder)")
    ap.add_argument("-o", "--output", default="music-name-check.csv", help="the spreadsheet to write (default: %(default)s)")
    args = ap.parse_args()
    if not os.path.isdir(args.music):
        sys.exit(f"Not a folder: {args.music}")

    problems, suggestions, total = check(args.music)
    rows = []
    for folder in sorted(problems, key=str.lower):
        for problem, files in problems[folder].items():
            examples = []
            for f in files[:3]:
                s = track_suggestion(os.path.splitext(f)[0]) if "File name" in problem or "Track number" in problem else ""
                examples.append(f + (f"  →  {s}{os.path.splitext(f)[1]}" if s and s != os.path.splitext(f)[0] else ""))
            rows.append({
                "Folder": folder,
                "Artist": folder.split(os.sep)[1] if folder.startswith(ROOT + os.sep) else "",
                "Problem": problem,
                "Files": len(files),
                "Examples (→ suggested name)": "\n".join(examples) + ("\n…" if len(files) > 3 else ""),
                "Suggested album folder": suggestions.get(folder, ""),
            })

    with open(args.output, "w", newline="", encoding="utf-8-sig") as out:  # utf-8-sig so Excel reads accents
        w = csv.DictWriter(out, fieldnames=["Folder", "Artist", "Problem", "Files", "Examples (→ suggested name)", "Suggested album folder"])
        w.writeheader()
        w.writerows(rows)

    bad_files = sum(r["Files"] for r in rows)
    print(f"Checked {total} music files: {len(problems)} folders have {bad_files} files that don't follow the format.")
    print(f"Spreadsheet: {os.path.abspath(args.output)}")


if __name__ == "__main__":
    main()
