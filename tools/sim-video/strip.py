"""One clip tick by tick, player's eyes beside the second view: strip.py <video.json> <shots.txt> <out.jpg> <clip, from 0> <from> <to> <step> [columns]

Ticks as in the client log (from the trip's start); the second number is the time in the clip. This is how to look at ladders, edges and stops.
"""
import json
import os
import sys

from PIL import Image, ImageDraw

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from compose import BEFORE
from shots import pictures
from trips import TICKS, Trip

video, shots, out = json.load(open(sys.argv[1], encoding="utf-8")), sys.argv[2], sys.argv[3]
clip, low, high, step = map(int, sys.argv[4:8])
cols = int(sys.argv[8]) if len(sys.argv) > 8 else 4
counts = [len(pictures(Trip(c["log"], c["trip"], c.get("profile", "p1")), video["fps"])) for c in video["clips"]]
base, count = 2 * sum(counts[:clip]), counts[clip]
ticks, w, h = range(low, high + 1, step), 240, 135
page = Image.new("RGB", (cols * (2 * w + 4), (len(ticks) + cols - 1) // cols * (h + 2)))
for i, tick in enumerate(ticks):
    n, x, y = min(count - 1, round(tick * video["fps"] / TICKS)), i % cols * (2 * w + 4), i // cols * (h + 2)
    eyes, behind = (Image.open(f"{shots}.frames/{base + view * count + n:05d}.png").convert("RGB") for view in (0, 1))
    a, b = behind.size
    page.paste(eyes.resize((w, h)), (x, y))
    page.paste(behind.crop((a // 4, b // 4, a * 3 // 4, b * 3 // 4)).resize((w, h)), (x + w, y))
    ImageDraw.Draw(page).text((x + 4, y + 3), f"t{tick} {tick / TICKS + BEFORE:.1f}s", fill=(255, 255, 0))
page.save(out, quality=88)
