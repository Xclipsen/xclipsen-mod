"""Shows single pictures of the finished layout before everything is drawn: preview.py <video.json> <name>-test.txt <every> <out> <picture>,<picture>...

Puts the pictures of a quick look (render.sh <video.json> <every>) in the places of the ones that are missing and lets compose.py draw <out>.<picture>.png.
"""
import json
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from shots import pictures
from trips import Trip

video, test, every, out, wanted = json.load(open(sys.argv[1], encoding="utf-8")), os.path.abspath(sys.argv[2]), int(sys.argv[3]), sys.argv[4], sys.argv[5]
full = test + ".preview"
os.makedirs(full + ".frames", exist_ok=True)
base = small = 0
for clip in video["clips"]:
    count = len(pictures(Trip(clip["log"], clip["trip"], clip.get("profile", "p1")), video["fps"]))
    drawn = len(range(0, count, every))
    for n in range(2 * count):
        link = f"{full}.frames/{base + n:05d}.png"
        os.path.islink(link) and os.remove(link)
        os.symlink(f"{test}.frames/{small + n // count * drawn + n % count // every:05d}.png", link)
    base, small = base + 2 * count, small + 2 * drawn
subprocess.run([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "compose.py"), sys.argv[1], full, out, wanted], check=True)
