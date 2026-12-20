#!/usr/bin/env python3
"""Summarises a Commission Macro sim run (Walk to Ore in the Glacite Tunnels) from its client.log:
the bot's own trace ([AMDBG] STATE, WALK TRIP, WALKER, COMMISSION, PICKOBULUS policy, STOP), the sim server's breaks,
Pickobulus uses and commission progress. Several logs print one row each, for comparing runs.

Usage: scripts/sim-walk-to-ore-report.py <client.log> [<client.log> ...]
"""
import re
import statistics
import sys

sys.dont_write_bytecode = True

TICK = re.compile(r"\[AMDBG t=(\d+)\] (.*)")
STATE = re.compile(r"STATE (\w+) -> (\w+) \((.*)\)")
TRIP = re.compile(r"WALK TRIP #(\d+) (\w+(?: up| goal| on the way)?) (\S+)->(\S+) ticks=(-?\d+) walked=(\S+) planned=(\S+) ores=(\d+) stalls=(\d+) replans=(\d+) falls=(\d+) offPaths=(\d+)")
POLICY = re.compile(r"PICKOBULUS policy (\w+) value=(\S+)t blocks=(\d+)")
STOP = re.compile(r"STOP '(.*?)' \((\w+)\)")
COMMISSION = re.compile(r"COMMISSION (.+?) (\S+ %|done) family=")
BREAK = re.compile(r"\[MiningSim\] BREAK (\S+) ")
ABILITY = re.compile(r"\[MiningSim\] ABILITY Pickobulus #(\d+) at (.+?) broke (\d+) \((.*?)\)")
PROGRESS = re.compile(r"\[MiningSim\] COMMISSIONS (.*)")
COMPLETE = re.compile(r"Commission Complete!")
START = re.compile(r"\[AMDBG t=(\d+)\] START ")
TRAVEL = re.compile(r"WALK (WARP|AOTV) #\d+ (\w+)")
CAMP = re.compile(r"CAMP first ore (\d+)t")


def parse(path):
    data = {
        "states": {}, "trips": [], "walker": {}, "policy": {}, "stop": "", "commissions": [], "breaks": {},
        "abilities": [], "progress": "", "completed": 0, "start": None, "end": None, "travel": {}, "camp": [], "returns": [],
    }
    state, since = None, None
    with open(path, encoding="utf-8", errors="replace") as handle:
        for line in handle:
            if match := TICK.search(line):
                tick, text = int(match.group(1)), match.group(2)
                if data["start"] is None and START.search(line):
                    data["start"] = tick
                    state, since = "MINING", tick
                data["end"] = tick
                if m := STATE.match(text):
                    if state is not None and since is not None:
                        data["states"][state] = data["states"].get(state, 0) + tick - since
                    state, since = m.group(2), tick
                elif m := TRIP.match(text):
                    data["trips"].append({
                        "outcome": m.group(2), "ticks": int(m.group(5)), "walked": float(m.group(6)),
                        "planned": float(m.group(7)), "ores": int(m.group(8)), "stalls": int(m.group(9)),
                        "replans": int(m.group(10)), "falls": int(m.group(11)), "offPaths": int(m.group(12)),
                    })
                elif text.startswith("WALKER "):
                    word = text.split()[1].rstrip(":")
                    if word in ("NO", "GIVE", "FAR"):
                        word = " ".join(text.split()[1:3]).rstrip(":")
                    data["walker"][word] = data["walker"].get(word, 0) + 1
                elif m := TRAVEL.match(text):
                    key = f"{'etherwarp' if m.group(1) == 'WARP' else 'transmission'} {m.group(2)}"
                    data["travel"][key] = data["travel"].get(key, 0) + 1
                elif m := CAMP.match(text):
                    data["camp"].append(int(m.group(1)))
                elif text.startswith("RETURN "):
                    data["returns"].append(text[len("RETURN "):].split(":")[0])
                elif m := POLICY.match(text):
                    data["policy"][m.group(1)] = data["policy"].get(m.group(1), 0) + 1
                elif m := STOP.match(text):
                    data["stop"] = f"{m.group(1)} ({m.group(2)})"
                    if state is not None and since is not None:
                        data["states"][state] = data["states"].get(state, 0) + tick - since
                        state = None
                elif m := COMMISSION.match(text):
                    data["commissions"].append(m.group(1))
                continue
            if m := BREAK.search(line):
                data["breaks"][m.group(1)] = data["breaks"].get(m.group(1), 0) + 1
            elif m := ABILITY.search(line):
                families = dict(pair.split("=") for pair in m.group(4).split(",") if "=" in pair)
                data["abilities"].append({"broke": int(m.group(3)), "families": {k: int(v) for k, v in families.items()}})
            elif m := PROGRESS.search(line):
                data["progress"] = m.group(1)
            elif COMPLETE.search(line) and "[MiningSim] CHAT" in line:
                data["completed"] += 1
    return data


def describe(path, data):
    run_ticks = (data["end"] or 0) - (data["start"] or 0)
    minutes = run_ticks / 1200 if run_ticks else float("nan")
    trips = data["trips"]
    outcomes = {}
    for trip in trips:
        outcomes[trip["outcome"]] = outcomes.get(trip["outcome"], 0) + 1
    ratios = [t["walked"] / t["planned"] for t in trips if t["outcome"] == "arrived" and t["planned"] >= 4]
    states = {k: v / run_ticks * 100 for k, v in data["states"].items()} if run_ticks else {}
    pick_blocks = {}
    for use in data["abilities"]:
        for family, count in use["families"].items():
            pick_blocks[family] = pick_blocks.get(family, 0) + count
    print(f"== {path}")
    print(f"run: {minutes:.2f} min stop: {data['stop'] or 'none'}")
    print("states: " + " ".join(f"{k}={v:.1f}%" for k, v in sorted(states.items(), key=lambda item: -item[1])))
    print(f"trips: {len(trips)} {outcomes} stalls={sum(t['stalls'] for t in trips)} replans={sum(t['replans'] for t in trips)} "
          f"falls={sum(t['falls'] for t in trips)} offPaths={sum(t['offPaths'] for t in trips)}")
    if ratios:
        ratios.sort()
        p90 = ratios[min(len(ratios) - 1, int(len(ratios) * 0.9))]
        print(f"walked/planned (planned >= 4): median {statistics.median(ratios):.2f} p90 {p90:.2f} max {ratios[-1]:.2f}; "
              f"detours (>1.5): {sum(1 for r in ratios if r > 1.5)}")
    if trips:
        print(f"trip length planned: median {statistics.median(t['planned'] for t in trips):.1f} max {max(t['planned'] for t in trips):.1f} blocks")
    print(f"walker: {data['walker']}")
    print(f"travel: {dict(sorted(data['travel'].items())) or 'walked only'}"
          + (f"; camp to first ore {', '.join(f'{t}t' for t in data['camp'])}" if data["camp"] else "")
          + (f"; returns: {', '.join(data['returns'])}" if data["returns"] else ""))
    print(f"mined: {data['breaks']}")
    empty = sum(1 for u in data["abilities"] if u["broke"] == 0)
    total = sum(data["breaks"].values()) + sum(u["broke"] for u in data["abilities"])
    print(f"pickobulus: {len(data['abilities'])} throws ({empty} broke nothing), {sum(u['broke'] for u in data['abilities'])} blocks {pick_blocks} policy={data['policy']}")
    print(f"ore total (mined + Pickobulus): {total} = {total / minutes:.1f}/min")
    print(f"commissions worked: {' > '.join(dict.fromkeys(data['commissions']))}; completed {data['completed']}")
    print(f"progress: {data['progress']}")
    return {
        "minutes": minutes, "trips": len(trips), "arrived": outcomes.get("arrived", 0),
        "gaveUp": outcomes.get("gave up", 0) + outcomes.get("stuck", 0),
        "walk": states.get("WALKING", 0.0), "mine": states.get("MINING", 0.0), "wait": states.get("WAITING", 0.0),
        "median": statistics.median(ratios) if ratios else float("nan"), "detours": sum(1 for r in ratios if r > 1.5),
        "throws": len(data["abilities"]), "pickBlocks": sum(u["broke"] for u in data["abilities"]),
        "empty": sum(1 for u in data["abilities"] if u["broke"] == 0),
        "mined": sum(data["breaks"].values()), "completed": data["completed"], "stop": data["stop"],
    }


def main(paths):
    rows = [(path, describe(path, parse(path))) for path in paths]
    if len(rows) < 2:
        return
    print()
    print("| run | min | trips | arrived | gave up | walk % | mine % | wait % | walked/planned | detours | throws (empty) | pick blocks | mined | ore/min | done | stop |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    for path, row in rows:
        name = path.rstrip("/").split("/")[-2] if path.endswith("client.log") else path
        print(f"| {name} | {row['minutes']:.1f} | {row['trips']} | {row['arrived']} | {row['gaveUp']} | {row['walk']:.1f} | {row['mine']:.1f} | "
              f"{row['wait']:.1f} | {row['median']:.2f} | {row['detours']} | {row['throws']} ({row['empty']}) | {row['pickBlocks']} | {row['mined']} | "
              f"{(row['mined'] + row['pickBlocks']) / row['minutes']:.1f} | "
              f"{row['completed']} | {row['stop'] or 'none'} |")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    main(sys.argv[1:])
