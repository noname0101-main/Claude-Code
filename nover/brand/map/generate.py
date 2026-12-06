#!/usr/bin/env python3
"""Builds the dotted world map used by the apps (world-map.png).

Input: ne_110m_land.geojson (Natural Earth, public domain) next to this file.
Output: world-map.png, white dots on transparency, and copies in the apps.

Projection: equirectangular, longitude -180..180 across the full width and
latitude 84..-58 down the full height (Antarctica and the far north are cut
off; no data centre is there). The apps place a server at

    x = (lon + 180) / 360 * width
    y = (84 - lat) / 142 * height

so these constants must stay in step with WorldMapProjection (Windows) and
WorldMapProjection.kt (Android).

Usage: python3 brand/map/generate.py   (needs Pillow)
"""
import json
import os
import shutil

from PIL import Image, ImageDraw, ImageStat

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.normpath(os.path.join(HERE, "..", ".."))

LAT_TOP, LAT_BOTTOM = 84.0, -58.0
WIDTH = 2160                      # 6 px per degree
HEIGHT = round(WIDTH * (LAT_TOP - LAT_BOTTOM) / 360)
STEP = 1.5                        # degrees between dots
DOT_RADIUS = 2.6                  # px in the output
MASK_SCALE = 4                    # mask pixels per output pixel
MIN_LAND = 0.25                   # share of a dot's cell that must be land
ALPHA = 255                       # dots are opaque white; the apps set opacity

COPIES = [
    "apps/windows/src/Nover.App/Assets/WorldMap.png",
    "apps/android/app/src/main/res/drawable-nodpi/world_map.png",
]


def project(lon, lat, w, h):
    return (lon + 180.0) / 360.0 * w, (LAT_TOP - lat) / (LAT_TOP - LAT_BOTTOM) * h


def land_mask():
    w, h = WIDTH * MASK_SCALE, HEIGHT * MASK_SCALE
    mask = Image.new("L", (w, h), 0)
    draw = ImageDraw.Draw(mask)
    with open(os.path.join(HERE, "ne_110m_land.geojson"), encoding="utf-8") as f:
        features = json.load(f)["features"]
    for feature in features:
        geometry = feature["geometry"]
        polygons = geometry["coordinates"] if geometry["type"] == "MultiPolygon" else [geometry["coordinates"]]
        for rings in polygons:
            for i, ring in enumerate(rings):
                draw.polygon([project(lon, lat, w, h) for lon, lat in ring], fill=0 if i else 255)
    return mask


def main():
    mask = land_mask()
    m = MASK_SCALE
    cell = STEP / 360.0 * WIDTH  # dot cell size in output px

    scale = 4  # supersampling for smooth dots
    big = Image.new("L", (WIDTH * scale, HEIGHT * scale), 0)
    draw = ImageDraw.Draw(big)
    dots = 0
    lat = LAT_TOP - STEP / 2
    while lat > LAT_BOTTOM:
        lon = -180 + STEP / 2
        while lon < 180:
            x, y = project(lon, lat, WIDTH, HEIGHT)
            box = (int((x - cell / 2) * m), int((y - cell / 2) * m), int((x + cell / 2) * m), int((y + cell / 2) * m))
            region = mask.crop(box)
            land = ImageStat.Stat(region).mean[0] / 255
            if land >= MIN_LAND:
                r = DOT_RADIUS * scale
                draw.ellipse((x * scale - r, y * scale - r, x * scale + r, y * scale + r), fill=255)
                dots += 1
            lon += STEP
        lat -= STEP

    alpha = big.resize((WIDTH, HEIGHT), Image.LANCZOS).point(lambda v: v * ALPHA // 255)
    out = Image.new("RGBA", (WIDTH, HEIGHT), (255, 255, 255, 0))
    out.putalpha(alpha)
    path = os.path.join(HERE, "world-map.png")
    out.save(path, optimize=True)
    for rel in COPIES:
        dest = os.path.join(ROOT, rel)
        os.makedirs(os.path.dirname(dest), exist_ok=True)
        shutil.copyfile(path, dest)
    print(f"{path}: {WIDTH}x{HEIGHT}, {dots} dots, {os.path.getsize(path)} bytes")


if __name__ == "__main__":
    main()
