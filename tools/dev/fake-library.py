#!/usr/bin/env python3
"""Makes a small made-up music library (FLAC files with tags and covers) for trying the apps in
the cloud: 4 artists, 6 albums, 30 songs of 15-30 s tones. Names follow the server's file name
format (Artist/YYYY - Album/NN - Title.flac). Needs ffmpeg.

Usage: fake-library.py FOLDER     (skips files that are already there)
"""
import os, subprocess, sys

ALBUMS = [  # artist, year, album, cover colors, songs
    ("Aurora Lane", 2021, "Northern Lights", "101b4a 2f7fa8 5ff0b8 a78bfa", ["Intro", "Glow", "Polar Night", "Aurora", "Snowfall", "Outro"]),
    ("Aurora Lane", 2023, "Late Bloom", "d9774f ffd9c2 7d2440", ["Bloom", "Petals", "Sunday", "Golden Hour", "Afterglow"]),
    ("The Midnight Collective", 2019, "City Sleeps", "27264a f4e4a6 0f0e24", ["Streetlights", "Neon Rain", "City Sleeps", "Taxi", "4 AM"]),
    ("Mira Sol", 2020, "Salt & Honey", "e2a93b fff3d1 c8611c", ["Saltwater", "Honey", "Driftwood", "Lighthouse", "Tide", "Home"]),
    ("Mira Sol", 2022, "Paper Planes", "8dbb9a fdfbf2 33604a", ["Runway", "Paper Planes", "Altitude"]),
    ("Kepler", 2018, "Orbit", "131316 e8e8ee f2563f", ["Launch", "Orbit I", "Orbit II", "Orbit III", "Reentry"]),
]

def run(*args):
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", *args], check=True)

def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    root = sys.argv[1]
    made = 0
    for artist, year, album, color, songs in ALBUMS:
        folder = os.path.join(root, artist, f"{year} - {album}")
        os.makedirs(folder, exist_ok=True)
        cover = os.path.join(folder, "cover.jpg")
        if not os.path.exists(cover):
            colors = color.split()
            stops = ":".join(f"c{i}=0x{c}" for i, c in enumerate(colors))
            run("-f", "lavfi", "-i", f"gradients=s=600x600:n={len(colors)}:{stops}:x0=60:y0=0:x1=520:y1=600:seed=1",
                "-frames:v", "1", cover)
        for n, title in enumerate(songs, 1):
            path = os.path.join(folder, f"{n:02d} - {title}.flac")
            if os.path.exists(path):
                continue
            seconds = 15 + (n * 7 + len(title)) % 16
            run("-f", "lavfi", "-i", f"sine=frequency={200 + 40 * n}:duration={seconds}", "-i", cover,
                "-map", "0:a", "-map", "1:v", "-c:v", "copy", "-disposition:v", "attached_pic",
                "-metadata", f"title={title}", "-metadata", f"artist={artist}",
                "-metadata", f"album_artist={artist}", "-metadata", f"album={album}",
                "-metadata", f"track={n}", "-metadata", f"date={year}", "-metadata", "genre=Pop", path)
            made += 1
    print(f"Library in {root} ({made} new songs).")

if __name__ == "__main__":
    main()
