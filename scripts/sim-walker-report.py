#!/usr/bin/env python3
"""Summarises a commission walker sim run (scripts/sim-walker.sh) from its client.log: the run line of WalkerSim, every
trip (planned and walked length against the unbounded reference, stalls, replans, falls, detours) and the Pickobulus
throws. Several logs print one row each, for comparing runs.

Usage: scripts/sim-walker-report.py <client.log> [<client.log> ...]
"""
import re
import statistics
import sys

RUN = re.compile(r"\[WalkerSim\] RUN minutes=(\S+) (.*)")
START = re.compile(r"\[WalkerSim\] START (.*)")
TRIP_START = re.compile(r"TRIP #(\d+) start (\S+) -> (\S+) ores=(\S+) rate=(\S+)/min planned=(\S+) \((\S+)\) ref=(\S+) \((\S+)\) straight=(\S+)")
TRIP_END = re.compile(r"TRIP #(\d+) end (\S+(?: up)?) ticks=(\d+) walked=(\S+) planned=(\S+) ref=(\S+) stalls=(\d+) backoffs=(\d+) replans=(\d+) falls=(\d+) offpaths=(\d+) detour=(\w+)")
THROW = re.compile(r"PICKOBULUS THROW at \S+ value=(\S+)t goal=(\d+) blocks=(\d+) readyFor=(\d+)t")
HARD = re.compile(r"HARD STUCK")
EVENT = re.compile(r"\[WalkerSim t=\d+\] EVENT (\w+)")


def number(text):
    try:
        return float(text)
    except ValueError:
        return float("nan")


def parse(path):
    run = {}
    start = ""
    trips = {}
    throws = []
    hard = 0
    events = {}
    with open(path, encoding="utf-8", errors="replace") as handle:
        for line in handle:
            if match := RUN.search(line):
                run = {"minutes": match.group(1)}
                for pair in match.group(2).split():
                    if "=" in pair:
                        key, value = pair.split("=", 1)
                        run[key] = value
            elif match := START.search(line):
                start = match.group(1)
            elif match := TRIP_START.search(line):
                trips.setdefault(int(match.group(1)), {}).update(
                    ores=match.group(4), planned=number(match.group(6)), ref=number(match.group(8)), straight=number(match.group(10)))
            elif match := TRIP_END.search(line):
                trips.setdefault(int(match.group(1)), {}).update(
                    outcome=match.group(2), ticks=int(match.group(3)), walked=number(match.group(4)), stalls=int(match.group(7)),
                    replans=int(match.group(9)), falls=int(match.group(10)), detour=match.group(12) == "true")
            elif match := THROW.search(line):
                throws.append((number(match.group(1)), int(match.group(2)), int(match.group(3)), int(match.group(4))))
            elif HARD.search(line):
                hard += 1
            elif match := EVENT.search(line):
                events[match.group(1)] = events.get(match.group(1), 0) + 1
    return run, start, trips, throws, hard, events


def report(path):
    run, start, trips, throws, hard, events = parse(path)
    print(f"== {path}")
    if start:
        print(f"start: {start}")
    if not run:
        print("no [WalkerSim] RUN line (run aborted?)")
    else:
        print("run: " + " ".join(f"{key}={value}" for key, value in run.items()))
    ended = [trip for trip in trips.values() if "outcome" in trip]
    arrived = [trip for trip in ended if trip["outcome"] == "arrived"]
    ratios = [trip["walked"] / trip["ref"] for trip in arrived if trip.get("ref", 0) and trip["ref"] >= 4]
    lengths = [trip["ref"] for trip in arrived if trip.get("ref") == trip.get("ref")]
    print(f"trips: {len(trips)} ended={len(ended)} arrived={len(arrived)} other={[t['outcome'] for t in ended if t['outcome'] != 'arrived']}")
    if lengths:
        print(f"trip length (ref): median {statistics.median(lengths):.1f} max {max(lengths):.1f} blocks")
    if ratios:
        ratios.sort()
        print(f"walked/ref (ref >= 4): median {statistics.median(ratios):.2f} p90 {ratios[int(len(ratios) * 0.9) - 1 if len(ratios) > 1 else 0]:.2f} max {ratios[-1]:.2f}")
    detours = [(number_, trip) for number_, trip in sorted(trips.items()) if trip.get("detour")]
    for number_, trip in detours:
        print(f"  detour trip #{number_}: walked {trip['walked']:.1f} vs ref {trip['ref']:.1f}, stalls {trip['stalls']}, replans {trip['replans']}")
    stalled = [(number_, trip) for number_, trip in sorted(trips.items()) if trip.get("stalls", 0) > 0]
    for number_, trip in stalled[:20]:
        print(f"  stalled trip #{number_}: {trip.get('outcome')} stalls {trip['stalls']} replans {trip['replans']} falls {trip['falls']}")
    print(f"events: {events} hard stuck: {hard}")
    if throws:
        values = [value for value, _, _, _ in throws]
        goals = [goal for _, goal, _, _ in throws]
        waits = [ready for _, _, _, ready in throws]
        print(f"pickobulus: {len(throws)} throws, value median {statistics.median(values):.0f}t mean {statistics.mean(values):.0f}t, "
              f"goal blocks mean {statistics.mean(goals):.1f}, held mean {statistics.mean(waits) / 20:.1f}s")
    return run


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    rows = [(path, report(path)) for path in sys.argv[1:]]
    if len(rows) > 1:
        print()
        keys = ["minutes", "goalPerMin", "goalMined", "pickoGoal", "walk", "search", "noSpot", "trips", "arrived", "stuck", "stalls",
                "replans", "falls", "hardStuck", "judged", "detours", "walkedPerRef", "throws", "avgThrow"]
        print("label".ljust(28) + "".join(key[:10].rjust(11) for key in keys))
        for path, run in rows:
            label = path.rstrip("/").split("/")[-2] if "/" in path else path
            print(label[:27].ljust(28) + "".join(str(run.get(key, "-"))[:10].rjust(11) for key in keys))
    return 0


if __name__ == "__main__":
    sys.exit(main())
