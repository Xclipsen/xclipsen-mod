"""The pictures the game has to draw for a video: shots.py <video.json> <shots.txt> [every n-th picture]

The video file names the trips in their order:
    {"fps": 30, "terrain": "<region folder>", "clips": [{"log": "<client.log>", "trip": "4b#1", "way": 2, "title": "Treppe runter"}, ...]}
Every trip is drawn twice, from the player's eyes and from behind and above; de.xclipsen.testmod.SimVideo reads the list.
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from camera import plan
from terrain import Terrain
from trips import TICKS, Trip


def pictures(trip, fps):
    """Picture times in ticks, to the end of the coasting after the arrival."""
    return [n * TICKS / fps for n in range(int((len(trip.rows) - 1) * fps / TICKS) + 1)]


def main():
    video = json.load(open(sys.argv[1], encoding="utf-8"))
    every = int(sys.argv[3]) if len(sys.argv) > 3 else 1
    shots, ways = [], []
    for number, clip in enumerate(video["clips"]):
        trip = Trip(clip["log"], clip["trip"], clip.get("profile", "p1"))
        ways += [f"{number} {x:.3f} {y:.3f} {z:.3f}" for x, y, z in (row["at"] for row in trip.rows)]
        yaws, pitches = plan(Terrain(video["terrain"], [row["at"] for row in trip.rows]), trip)
        for view in "FB":
            for tick in pictures(trip, video["fps"])[::every]:
                m = trip.moment(tick)
                a, b, share = m["i"], min(m["i"] + 1, len(yaws) - 1), tick - m["i"]
                yaw, pitch = (values[a] + (values[b] - values[a]) * share for values in (yaws, pitches))
                shots.append(f"{view} {number * 2 + 'FB'.index(view)} {m['at'][0]:.4f} {m['at'][1]:.4f} {m['at'][2]:.4f} {m['yaw']:.3f} {m['pitch']:.3f} "
                             f"{m['slot']} {int(m['sneak'])} {m['eye']:.3f} {m['body']:.2f} {m['legs']:.4f} {m['swing']:.3f} {yaw:.3f} {pitch:.3f} {number} {tick:.3f}")
        print(f"{clip['trip']:10} {len(trip.rows)} ticks, {trip.length} until {trip.outcome}, best {trip.best}")
    open(sys.argv[2], "w").write("\n".join(shots) + "\n")
    open(sys.argv[2] + ".ways", "w").write("\n".join(ways) + "\n")
    print(len(shots), "pictures")


if __name__ == "__main__":
    main()
