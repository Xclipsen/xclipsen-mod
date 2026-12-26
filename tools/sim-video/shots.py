"""The pictures the game has to draw for a video: shots.py <video.json> <shots.txt> [every n-th picture]

The video file names the trips in their order:
    {"fps": 30, "terrain": "<region folder>", "clips": [{"log": "<client.log>", "trip": "4b#1", "way": 2, "title": "Treppe runter"}, ...]}
Every trip is drawn twice, from the player's eyes and from behind and above; de.xclipsen.testmod.SimVideo reads the list.

A narrow building is cut open instead: "cut": {"box": [x, y, z, x, y, z], "inside": [x, y, z, x, y, z], "back": 14} for the whole video. While
the player is in "inside", the second view stands south of him, looks north, and the blocks of "box" are not there.
"""
import json
import math
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from camera import plan
from terrain import Terrain
from trips import TICKS, Trip


def pictures(trip, fps):
    """Picture times in ticks, to the end of the coasting after the arrival."""
    return [n * TICKS / fps for n in range(int((len(trip.rows) - 1) * fps / TICKS) + 1)]


def inside(cut, trip):
    """From when to when the player is in the building that is cut open, as (first, last) ticks. Short visits and short ways out do not count."""
    if not cut:
        return []
    a, spans = cut["inside"], []
    for i, row in enumerate(trip.rows):
        if all(a[n] <= row["at"][n] <= a[n + 3] for n in range(3)):
            if spans and i - spans[-1][1] <= 30:
                spans[-1][1] = i
            else:
                spans.append([i, i])
    return [(first, last) for first, last in spans if last - first >= 20]


def span_of(spans, tick):
    return next((span for span in spans if span[0] <= tick <= span[1]), None)


def outside(cut, trip, spans):
    """Per tick in the building where the camera in front of the cut stands: it rises and sinks smoothly with the player."""
    weights = [math.exp(-(d / 7.0) ** 2 / 2) for d in range(-21, 22)]
    rows, places = [row["at"] for row in trip.rows], {}
    middle = (cut["inside"][0] + cut["inside"][3]) / 2
    for first, last in spans:
        smooth = lambda n, i: sum(w * rows[max(first, min(last, i + d))][n] for w, d in zip(weights, range(-21, 22))) / sum(weights)
        for i in range(first, last + 1):
            places[i] = (middle + (smooth(0, i) - middle) * 0.35, smooth(1, i) + cut.get("up", 3.2), cut["box"][2] + cut.get("back", 14))
    return places


def main():
    video = json.load(open(sys.argv[1], encoding="utf-8"))
    every = int(sys.argv[3]) if len(sys.argv) > 3 else 1
    shots, ways = [], []
    cut = video.get("cut")
    if cut:
        open(sys.argv[2] + ".cut", "w").write(" ".join(map(str, cut["box"])))
    elif os.path.exists(sys.argv[2] + ".cut"):
        os.remove(sys.argv[2] + ".cut")
    for number, clip in enumerate(video["clips"]):
        trip = Trip(clip["log"], clip["trip"], clip.get("profile", "p1"))
        ways += [f"{number} {x:.3f} {y:.3f} {z:.3f}" for x, y, z in (row["at"] for row in trip.rows)]
        yaws, pitches = plan(Terrain(video["terrain"], [row["at"] for row in trip.rows]), trip)
        spans = inside(cut, trip)
        places = outside(cut, trip, spans)
        for view in "FB":
            for tick in pictures(trip, video["fps"])[::every]:
                m = trip.moment(tick)
                a, b, share = m["i"], min(m["i"] + 1, len(yaws) - 1), tick - m["i"]
                yaw, pitch = (values[a] + (values[b] - values[a]) * share for values in (yaws, pitches))
                span = span_of(spans, tick) if view == "B" else None
                opened = span is not None
                spot = ""
                if opened:
                    yaw, pitch = 180.0, cut.get("pitch", 10.0)
                    spot = " " + " ".join(f"{places[a][n] + (places[min(b, span[1])][n] - places[a][n]) * share:.4f}" for n in range(3))
                shots.append(f"{'C' if opened else view} {number * 2 + 'FB'.index(view)} {m['at'][0]:.4f} {m['at'][1]:.4f} {m['at'][2]:.4f} {m['yaw']:.3f} {m['pitch']:.3f} "
                             f"{m['slot']} {int(m['sneak'])} {m['eye']:.3f} {m['body']:.2f} {m['legs']:.4f} {m['swing']:.3f} {yaw:.3f} {pitch:.3f} {number} {tick:.3f}{spot}")
        print(f"{clip['trip']:10} {len(trip.rows)} ticks, {trip.length} until {trip.outcome}, best {trip.best}")
    open(sys.argv[2], "w").write("\n".join(shots) + "\n")
    open(sys.argv[2] + ".ways", "w").write("\n".join(ways) + "\n")
    print(len(shots), "pictures")


if __name__ == "__main__":
    main()
