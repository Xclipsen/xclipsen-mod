#!/usr/bin/env python3
"""Step statistics of the Auto Miner's target order from its debug trace (`[AMDBG t=N] TARGET x, y, z ...` lines).

Usage: scripts/miner-target-steps.py <latest.log or uploaded trace> [more logs...]

For every two consecutive TARGET lines at most 60 ticks apart: the distance between the two blocks (block centres), the
share of steps to a face neighbour, a face or edge neighbour (the same vein) and any touching block, and the camera turn
before the target (the ROT line logged right before it). A START or STOP line ends a sequence. Reads the files only.
"""
import re
import statistics
import sys

TARGET = re.compile(r"\[AMDBG t=(\d+)\] TARGET (-?\d+), (-?\d+), (-?\d+) (\S+)")
ROT = re.compile(r"\[AMDBG t=\d+\] ROT ([\d.]+)deg")
BREAK = re.compile(r"\[AMDBG t=\d+\] (START|STOP) ")
MAX_GAP_TICKS = 60


def steps(lines):
    previous = None
    turn = None
    for line in lines:
        if BREAK.search(line):
            previous = None
            continue
        match = ROT.search(line)
        if match:
            turn = float(match.group(1))
            continue
        match = TARGET.search(line)
        if not match:
            continue
        tick, x, y, z = (int(match.group(i)) for i in range(1, 5))
        if previous is not None and tick - previous[0] <= MAX_GAP_TICKS:
            dx, dy, dz = x - previous[1], y - previous[2], z - previous[3]
            yield (dx, dy, dz), turn
        previous = (tick, x, y, z)
        turn = None


def main():
    if len(sys.argv) < 2:
        print(__doc__.strip())
        return 2
    lines = []
    for path in sys.argv[1:]:
        with open(path, encoding="utf-8", errors="replace") as handle:
            lines.extend(handle)
    found = list(steps(lines))
    if not found:
        print("no consecutive TARGET lines")
        return 1
    distances = [(dx * dx + dy * dy + dz * dz) ** 0.5 for (dx, dy, dz), _ in found]
    face = sum(1 for (dx, dy, dz), _ in found if abs(dx) + abs(dy) + abs(dz) == 1)
    edge = sum(1 for (dx, dy, dz), _ in found if max(abs(dx), abs(dy), abs(dz)) == 1 and abs(dx) + abs(dy) + abs(dz) <= 2)
    touching = sum(1 for (dx, dy, dz), _ in found if max(abs(dx), abs(dy), abs(dz)) == 1)
    far = sum(1 for d in distances if d > 3.0)
    turns = [turn for _, turn in found if turn is not None]
    count = len(found)
    print(f"steps: {count}")
    print(f"distance: median {statistics.median(distances):.2f}, mean {statistics.mean(distances):.2f}, > 3 blocks {far} ({far / count:.0%})")
    print(f"adjacent: face {face} ({face / count:.0%}), face or edge {edge} ({edge / count:.0%}), touching {touching} ({touching / count:.0%})")
    if turns:
        print(f"turn before a target: median {statistics.median(turns):.1f} deg, mean {statistics.mean(turns):.1f} deg, over 60 deg {sum(1 for t in turns if t > 60) / len(turns):.0%}")
    reversals = 0
    for (first, _), (second, _) in zip(found, found[1:]):
        if sum(a * b for a, b in zip(first, second)) < 0:
            reversals += 1
    if count > 1:
        print(f"direction reversals (next step against the last one): {reversals} ({reversals / (count - 1):.0%})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
