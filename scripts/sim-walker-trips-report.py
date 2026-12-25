#!/usr/bin/env python3
"""Compares commission walker travel runs (XCLIPSEN_WALK_TRIPS of scripts/sim-walker.sh) from their client.log: per trip
the ticks, warps and falls; over the run the ticks standing still before a click, the ticks between chained clicks, the
warp outcomes, and how straight and steady the walk and the camera are.

Usage: scripts/sim-walker-trips-report.py <client.log> [<client.log> ...]
"""
import math
import re
import statistics
import sys

TICK = re.compile(r"\[Trips t=(\d+)\] TICK (\d+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) slot=(\d+) ground=(\d) fall=(\S+) click=(-?\d+)")
BEGIN = re.compile(r"\[Trips t=(\d+)\] TRIP (\d+) begin (\S+) -> (\S+)")
END = re.compile(r"\[Trips t=(\d+)\] TRIP (\d+) end (.+?) ticks=(\d+) walked=(\S+) planned=(\S+) stalls=(\S+) replans=(\S+) falls=(\S+) "
                 r"offpaths=(\S+) warps=(\S+) transmissions=(\S+) warpFails=(\S+) fps=(\d+)")
EVENT = re.compile(r"\[Trips t=(\d+)\] EVENT (WARP|AOTV) (\w+)")

STILL = 0.03  # blocks per tick
CHAIN = 25  # clicks at most this far apart belong to one chain


def wrap(degrees):
    return (degrees + 180.0) % 360.0 - 180.0


def parse(path):
    trips, ticks, events = {}, {}, []
    with open(path, encoding="utf-8", errors="replace") as handle:
        for line in handle:
            if match := TICK.search(line):
                g = match.groups()
                ticks.setdefault(int(g[1]), []).append(dict(
                    t=int(g[0]), x=float(g[2]), y=float(g[3]), z=float(g[4]), yaw=float(g[5]), pitch=float(g[6]), keys=g[7], phase=g[8],
                    slot=int(g[9]), ground=g[10] == "1", fall=float(g[11]), click=int(g[12])))
            elif match := BEGIN.search(line):
                trips[int(match.group(2))] = dict(route=f"{match.group(3)}>{match.group(4)}")
            elif match := END.search(line):
                g = match.groups()
                trips.setdefault(int(g[1]), {}).update(
                    outcome=g[2], ticks=int(g[3]), walked=float(g[4]), stalls=g[6], replans=g[7], falls=g[8], offpaths=g[9], warps=g[10],
                    transmissions=g[11], fails=g[12], fps=int(g[13]))
            elif match := EVENT.search(line):
                events.append((int(match.group(1)), match.group(2), match.group(3)))
    return trips, ticks, events


def measure(rows, kinds):
    """Clicks (tick, kind, ticks still before it), and the walk's heading and camera steadiness of one trip's ticks."""
    clicks, turn, blocks, key_changes, walk_ticks = [], 0.0, 0.0, 0, 0
    yaw_steps, yaw_jerks, pitches = [], [], []
    still, last_click = 0, rows[0]["click"] if rows else -1
    sneaks = [0, 0]
    heading = previous = None
    for row in rows:
        if previous is not None and row["t"] == previous["t"] + 1:
            dx, dz = row["x"] - previous["x"], row["z"] - previous["z"]
            moved = math.hypot(dx, dz)
            still = still + 1 if moved < STILL else 0
            step = wrap(row["yaw"] - previous["yaw"])
            yaw_steps.append(abs(step))
            if row["phase"] == "WALKING" and previous["phase"] == "WALKING" and moved < 3.0:
                walk_ticks += 1
                if "C" in row["keys"]:
                    sneaks[0] += 1
                    sneaks[1] += "C" not in previous["keys"]
                pitches.append(row["pitch"])
                yaw_jerks.append(abs(step - wrap(previous.get("step", 0.0))))
                if row["keys"] != previous["keys"]:
                    key_changes += 1
                if moved > 0.08:
                    angle = math.degrees(math.atan2(dz, dx))
                    if heading is not None:
                        turn += abs(wrap(angle - heading))
                        blocks += moved
                    heading = angle
            else:
                heading = None
            row["step"] = step
        if row["click"] < 0 <= last_click and clicks and clicks[-1][0] == last_click:
            clicks.pop()  # The crosshair guard dropped it: never sent.
        if row["click"] < 0:
            last_click = -1
        if row["click"] >= 0 and row["click"] != last_click:
            clicks.append((row["t"], kinds(row["t"]), still))
            last_click = row["click"]
        previous = row
    return dict(clicks=clicks, turn=turn, blocks=blocks, key_changes=key_changes, walk_ticks=walk_ticks, yaw_steps=yaw_steps,
                yaw_jerks=yaw_jerks, pitches=pitches, sneaks=sneaks, max_fall=max((row["fall"] for row in rows), default=0.0))


def spread(values):
    if not values:
        return "-"
    ordered = sorted(values)
    return (f"n={len(ordered)} median {statistics.median(ordered):g} mean {statistics.mean(ordered):.1f} "
            f"p10 {ordered[int(len(ordered) * 0.1)]:g} p90 {ordered[min(len(ordered) - 1, int(len(ordered) * 0.9))]:g} max {ordered[-1]:g}")


def report(path):
    trips, ticks, events = parse(path)
    print(f"== {path}")
    starts = [(tick, kind) for tick, kind, detail in events if detail == "start"]

    def kind_at(tick):
        return next((kind for start, kind in reversed(starts) if start <= tick), "?")

    stills, gaps, ether_gaps, summary = {"WARP": [], "AOTV": []}, [], [], {}
    turn = blocks = changes = walk_ticks = 0.0
    steps, jerks, pitches, sneaks = [], [], [], [0, 0]
    for number, trip in sorted(trips.items()):
        measured = measure(ticks.get(number, []), kind_at)
        clicks = measured["clicks"]
        for (tick, kind, still) in clicks:
            stills.setdefault(kind, []).append(still)
        own = [(b[0] - a[0], a[1], b[1]) for a, b in zip(clicks, clicks[1:]) if b[0] - a[0] <= CHAIN]
        gaps += [gap for gap, _, _ in own]
        ether_gaps += [gap for gap, a, b in own if a == b == "WARP"]
        turn, blocks = turn + measured["turn"], blocks + measured["blocks"]
        changes, walk_ticks = changes + measured["key_changes"], walk_ticks + measured["walk_ticks"]
        sneaks = [a + b for a, b in zip(sneaks, measured["sneaks"])]
        steps += measured["yaw_steps"]
        jerks += measured["yaw_jerks"]
        pitches += measured["pitches"]
        summary[number] = trip.get("ticks")
        print(f"  #{number:<2} {trip.get('route', '?'):<28} {trip.get('outcome', 'running'):<10} ticks={trip.get('ticks', '-'):<4} warps={trip.get('warps')} "
              f"(aotv={trip.get('transmissions')}) fails={trip.get('fails')} falls={trip.get('falls')} maxFall={measured['max_fall']:.1f} replans={trip.get('replans')} "
              f"stalls={trip.get('stalls')} gaps={[gap for gap, _, _ in own]} fps={trip.get('fps')}")
    outcomes = {}
    for _, kind, detail in events:
        outcomes[f"{kind} {detail}"] = outcomes.get(f"{kind} {detail}", 0) + 1
    arrived = [trip["ticks"] for trip in trips.values() if trip.get("outcome") == "arrived"]
    print(f"total ticks: {sum(arrived)} over {len(arrived)}/{len(trips)} arrived trips")
    print(f"still before an etherwarp click: {spread(stills['WARP'])}")
    print(f"still before a transmission click: {spread(stills['AOTV'])}")
    print(f"ticks between chained clicks (<= {CHAIN}): {spread(gaps)}; etherwarp to etherwarp: {spread(ether_gaps)}")
    print(f"warp events: {dict(sorted(outcomes.items()))}")
    if blocks:
        print(f"walk: heading turned {turn / blocks:.1f} deg per block, {changes * 100 / max(1, walk_ticks):.0f} key changes per 100 ticks, "
              f"camera pitch median {statistics.median(pitches):.0f}, sneaking {sneaks[0]} of {walk_ticks:.0f} ticks in {sneaks[1]} stretches")
    if steps:
        print(f"camera: yaw per tick max {max(steps):.0f}, walk yaw step change mean {statistics.mean(jerks) if jerks else 0:.2f} deg")
    return summary


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    runs = [report(path) for path in sys.argv[1:]]
    if len(runs) > 1:
        print("\nticks per trip")
        for number in sorted(set().union(*runs)):
            print(f"  #{number:<3}" + "".join(str(run.get(number, "-")).rjust(8) for run in runs))
    return 0


if __name__ == "__main__":
    sys.exit(main())
