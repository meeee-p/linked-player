#!/usr/bin/env python3
"""Draws the app icon, two linked play buttons, and writes it for every app from the same shapes:

  Android  res/drawable/ic_launcher_foreground.xml and ic_launcher_background.xml
  iPhone   ios/LinkedPlayer/Assets.xcassets/AppIcon.appiconset/icon-1024.png
  Windows  desktop-rs/icon.ico (the exe, the shortcuts, the installer, the taskbar), and in desktop-rs/ui/ icon.png
           (the window, if the exe's can't be loaded) and icon-small.png (the app's own title bar)

Usage: tools/dev/app-icon.py        (needs `pip install shapely pillow`, and Playwright's Chromium)
Change the colors or the shape here, run it, and commit what it wrote.
"""
import io
import math
import pathlib
import subprocess
import tempfile

from PIL import Image
from shapely import affinity
from shapely.geometry import Polygon
from shapely.ops import unary_union

ROOT = pathlib.Path(__file__).resolve().parents[2]
TOP, BOTTOM = "#C681F2", "#7429BE"  # the background, from top to bottom
FRONT, BACK = "#FFFFFF", "#E0B8FB"  # the left play button, the right one
SIZE, MID = 1024, 512
RADIUS = 347  # how far the drawing reaches from the middle of a 1024 px icon


def shapes(line=56, gap=17):
    """The two play buttons (left, right), each going over the other once, with a small gap there."""
    triangle = Polygon([(0, 0), (0, 430), (372, 215)]).buffer(-58, join_style=2).buffer(58, quad_segs=32)
    left = triangle.buffer(line / 2, quad_segs=32).difference(triangle.buffer(-line / 2, quad_segs=32))
    right = affinity.translate(left, 172, 0)
    a, b = left, right
    for crossing in left.intersection(right).geoms:
        near = crossing.buffer(gap + 22)
        if crossing.centroid.y < 215:
            b = b.difference(left.buffer(gap).intersection(near))
        else:
            a = a.difference(right.buffer(gap).intersection(near))
    x0, y0, x1, y1 = unary_union([a, b]).bounds
    a, b = (affinity.translate(s, MID - (x0 + x1) / 2, MID - (y0 + y1) / 2) for s in (a, b))
    reach = max(math.hypot(x - MID, y - MID) for x, y in unary_union([a, b]).convex_hull.exterior.coords)
    return [affinity.scale(s, RADIUS / reach, RADIUS / reach, origin=(MID, MID)) for s in (a, b)]


def path(shape, scale=1.0, middle=MID, digits=1):
    """An SVG / Android path, drawn around [middle]."""
    out = []
    shape = shape.simplify(0.15)
    for part in getattr(shape, "geoms", [shape]):
        if part.area < 60:
            continue  # a sliver left where two edges meet
        for ring in [part.exterior, *part.interiors]:
            points = (f"{middle + (x - MID) * scale:.{digits}f},{middle + (y - MID) * scale:.{digits}f}" for x, y in list(ring.coords)[:-1])
            out.append("M" + "L".join(points) + "Z")
    return "".join(out)


def android():
    res = ROOT / "app/src/main/res/drawable"
    # An icon is 108 wide there, of which launchers show the middle 72.
    front, back = (path(s, 72 / SIZE, 54, 2) for s in shapes())
    (res / "ic_launcher_foreground.xml").write_text(f"""<?xml version="1.0" encoding="utf-8"?>
<!-- Linked Player icon: two linked play buttons. Made by tools/dev/app-icon.py; change it there. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
        android:fillColor="{BACK}"
        android:fillType="evenOdd"
        android:pathData="{back}" />
    <path
        android:fillColor="{FRONT}"
        android:fillType="evenOdd"
        android:pathData="{front}" />
</vector>
""")
    (res / "ic_launcher_background.xml").write_text(f"""<?xml version="1.0" encoding="utf-8"?>
<!-- Behind the icon. Made by tools/dev/app-icon.py; change it there. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0,0H108V108H0Z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="54"
                android:startY="18"
                android:endX="54"
                android:endY="90"
                android:startColor="{TOP}"
                android:endColor="{BOTTOM}" />
        </aapt:attr>
    </path>
</vector>
""")


def svg(size, rounded, zoom=1.0, line=56, gap=17):
    """The whole icon. [rounded] = its own corners and a light edge (Windows); iOS adds its own."""
    front, back = (path(s, zoom) for s in shapes(line, gap))
    corner = 'rx="230"' if rounded else ""
    edge = f'<rect x="5" y="5" width="1014" height="1014" rx="225" fill="none" stroke="url(#edge)" stroke-width="10"/>' if rounded and size >= 64 else ""
    shadow = 'style="filter: drop-shadow(0 14px 18px rgba(0,0,0,.2))"' if size >= 64 else ""
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 1024 1024" style="display:block">
<defs><linearGradient id="back" x1="0" y1="0" x2="0" y2="1"><stop stop-color="{TOP}"/><stop offset="1" stop-color="{BOTTOM}"/></linearGradient>
<linearGradient id="edge" x1="0" y1="0" x2=".4" y2="1"><stop stop-color="#fff" stop-opacity=".6"/><stop offset=".45" stop-color="#fff" stop-opacity="0"/><stop offset="1" stop-color="#fff" stop-opacity=".25"/></linearGradient></defs>
<rect width="1024" height="1024" {corner} fill="url(#back)"/>{edge}
<g {shadow} fill-rule="evenodd"><path d="{back}" fill="{BACK}"/><path d="{front}" fill="{FRONT}"/></g></svg>"""


def pictures(drawings):
    """Each (svg, size) as a picture, drawn by Chromium."""
    with tempfile.TemporaryDirectory() as folder:
        folder = pathlib.Path(folder)
        for i, (drawing, _) in enumerate(drawings):
            (folder / f"{i}.html").write_text(f'<body style="margin:0;background:transparent">{drawing}</body>')
        sizes = ",".join(str(size) for _, size in drawings)
        subprocess.run(["node", "-e", f"""
const {{ chromium }} = require('playwright');
(async () => {{
  const browser = await chromium.launch(), page = await browser.newPage();
  for (const [i, size] of [{sizes}].entries()) {{
    await page.setViewportSize({{ width: size, height: size }});
    await page.goto('file://{folder}/' + i + '.html');
    await page.screenshot({{ path: '{folder}/' + i + '.png', omitBackground: true }});
  }}
  await browser.close();
}})().catch((e) => {{ console.error(e); process.exit(1); }});"""], check=True)
        return [Image.open(io.BytesIO((folder / f"{i}.png").read_bytes())).convert("RGBA") for i in range(len(drawings))]


def main():
    android()
    sizes = [16, 20, 24, 32, 40, 48, 64, 128, 256]  # 20 and 40: a screen at 125%
    # At the smallest sizes the lines would be thinner than a pixel: drawn bigger and thicker there.
    small = {16: dict(zoom=1.2, line=70, gap=22), 20: dict(zoom=1.17, line=67, gap=21), 24: dict(zoom=1.15, line=64, gap=20), 32: dict(zoom=1.08)}
    # The title bar's is 16 px, 32 on a screen at 200%.
    phone, title, *windows = pictures([(svg(1024, False), 1024), (svg(32, True, **small[16]), 32)] + [(svg(s, True, **small.get(s, {})), s) for s in sizes])
    phone.convert("RGB").save(ROOT / "ios/LinkedPlayer/Assets.xcassets/AppIcon.appiconset/icon-1024.png", optimize=True)
    windows[-1].save(ROOT / "desktop-rs/ui/icon.png", optimize=True)
    title.save(ROOT / "desktop-rs/ui/icon-small.png", optimize=True)
    windows[-1].save(ROOT / "desktop-rs/icon.ico", sizes=[(s, s) for s in sizes], append_images=windows[:-1])


if __name__ == "__main__":
    main()
