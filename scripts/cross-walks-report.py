#!/usr/bin/env python3
"""Sums up offline crossings (scripts/cross-walks.sh): what went wrong most often, by cause, and several states of the mod side by side.

Usage: scripts/cross-walks-report.py [--top 20] [--profiles p1] [--history <file.tsv>] <name>=<out folder> [<name>=<out folder> ...]

The last folder is the state in question, the others stand beside it; way by way it is compared with the first. An incident is a chain of findings close together, named after the
first one; its cost is the time against a steady sprint. "per 100" always means per 100 blocks walked on foot.
"""
import argparse
import collections
import os
import re
import statistics
import sys

W = "island id profile seed leg outcome ticks walked flown straight replans legs warps slow first keys rest moving hurt swings start goal best_ticks best_blocks beside turned pans jumps".split()
I = "island id profile seed kind cause place floor tick at lost length kinds".split()
F = "island id profile seed kind cause place floor tick at amount".split()
# Nothing a walker could do better: vanilla's body does it at this speed; and what is counted in ticks of its own.
FAIR = {"slower", "runs before it looks", "turns round on the run"}
NUMBERS = {"ticks", "walked", "flown", "straight", "replans", "legs", "warps", "slow", "first", "keys", "rest", "moving", "hurt", "swings", "best_ticks", "best_blocks", "beside", "turned", "pans", "jumps", "tick", "lost", "length", "amount"}


def rows(path, names):
    out = []
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            values = dict(zip(names, line.rstrip("\n").split("\t")))
            for name in NUMBERS & values.keys():
                values[name] = float(values[name])
            out.append(values)
    return out


class State:
    def __init__(self, name, folder):
        self.name = name
        self.walks, self.incidents, self.findings = rows(folder + "/walks.tsv", W), rows(folder + "/incidents.tsv", I), rows(folder + "/findings.tsv", F)

    def of(self, test):
        other = State.__new__(State)
        other.name = self.name
        other.walks, other.incidents, other.findings = [w for w in self.walks if test(w)], [i for i in self.incidents if test(i)], [f for f in self.findings if test(f)]
        return other


def verdict(walk):
    """What the walker's own search says about the same goal with the whole map in view."""
    whole = walk["outcome"].partition(" | whole map: ")[2]
    start, _, end = re.sub(r", \d+k cells looked at", "", whole).partition(", from the end ")
    if "nothing to stand on" in whole:
        return "the goal is on a block it does not know as a floor"
    if start.endswith("not on a cell"):
        return "the start is on a block it does not know as a floor"
    if not start.endswith("a way"):
        return "no way with its moves (drops over 3 blocks, gaps, ladders, water)"
    return {"a way": "there is a way, also from where it gave up", "no way": "there was a way, but it went where none leads out"}.get(end, "there was a way; it ended in the air or on an odd block")


def outcome(walk):
    """How it ended, without places."""
    text = re.sub(r"-?\d+(\.\d+)?(,-?\d+(\.\d+)?)*", "", walk["outcome"].partition(" | whole map: ")[0])
    text = re.sub(r"(no way to the goal).*", r"\1", text)
    text = re.sub(r"(stalled).*", r"\1", text)
    return re.sub(r"\s+", " ", re.sub(r"\bfrom\b.*|\bblocks away\b", "", text)).strip(" :")


def numbers(state):
    walks = state.walks
    done = [w for w in walks if w["outcome"] == "arrived" and w["best_ticks"] > 0]
    blocks = sum(w["walked"] for w in walks) or 1.0
    ticks = sum(w["ticks"] for w in walks) or 1.0
    hard = [i for i in state.incidents if i["kind"] not in FAIR]
    kinds = collections.Counter(f["kind"] for f in state.findings)

    def per(count):
        return 100.0 * count / blocks

    return {
        "walks": len(walks), "arrived %": 100.0 * sum(w["outcome"] == "arrived" for w in walks) / max(1, len(walks)), "km on foot": blocks / 1000.0,
        "ticks / best": sum(w["ticks"] for w in done) / max(1.0, sum(w["best_ticks"] for w in done)),
        "blocks / shortest": sum(w["walked"] + w["flown"] for w in done) / max(1.0, sum(w["best_blocks"] for w in done)),
        "incidents per 100": per(len(hard)), "lost ticks per 100": per(sum(i["lost"] for i in hard)),
        "up-down stutter per 100": per(kinds["bob"]), "all ups and downs per 100": per(sum(w["swings"] for w in walks)), "to and fro per 100": per(kinds["to and fro"]), "speed dips per 100": per(kinds["dip"]),
        "down but up/back per 100": per(kinds["down, but up or back"]), "jumps with autostep per 100": per(kinds["jump with autostep"]),
        "standing % of ticks": 100.0 * sum(w["slow"] for w in walks) / ticks, "stalls per 100": per(kinds["stall"]), "new plans per 100": per(kinds["plan"] + kinds["late plan"]), "late plans per 100": per(kinds["late plan"]),
        "falls per 1000": 10 * per(kinds["fall"]), "ledges in a drop per 1000": 10 * per(kinds["ledge"]), "ticks in harm per 1000": 10 * per(sum(w["hurt"] for w in walks)), "keys per second": 20.0 * sum(w["keys"] for w in walks) / ticks,
        "looks away per 100": per(kinds["walks where it does not look"]), "view jumps per 100": per(kinds["view jumps"]),
        "runs before it looks, % of ticks": 100.0 * sum(f["amount"] for f in state.findings if f["kind"] == "runs before it looks") / ticks, "turns round on the run per 1000": 10 * per(kinds["turns round on the run"]), "camera at rest %": 100.0 * sum(w["rest"] for w in walks) / max(1.0, sum(w["moving"] for w in walks)),
        "degrees turned a second": 20.0 * sum(w.get("turned", 0.0) for w in walks) / ticks, "turns over 40 degrees in 10 ticks, a minute": 1200.0 * sum(w.get("pans", 0.0) for w in walks) / ticks,
        "sprint jumps per 100": per(sum(w.get("jumps", 0.0) for w in walks)),
        "comes to rest off the goal, blocks": sum(w.get("beside", 0.0) for w in done) / max(1, len(done)),
    }


def show(title, columns, table):
    print(f"\n### {title}\n")
    print("| " + " | ".join(columns) + " |")
    print("|" + "---|" * len(columns))
    for row in table:
        print("| " + " | ".join(str(cell) for cell in row) + " |")


def text(value):
    return f"{value:.0f}" if value >= 100 or value == int(value) else f"{value:.1f}" if value >= 10 else f"{value:.2f}"


def merged(cause):
    return re.sub(r", on the (way down|way up|level)$", "", cause)


def causes(states, top):
    """The most frequent first findings of the last state, with the others' counts and three places on different islands."""
    last = states[-1]
    groups = collections.defaultdict(list)
    for incident in last.incidents:
        if incident["kind"] not in FAIR:
            groups[incident["kind"], merged(incident["cause"])].append(incident)
    blocks = [sum(w["walked"] for w in state.walks) or 1.0 for state in states]
    counts = [collections.Counter((i["kind"], merged(i["cause"])) for i in state.incidents) for state in states]
    table = []
    for number, (key, group) in enumerate(sorted(groups.items(), key=lambda item: -len(item[1]))[:top], 1):
        places = collections.Counter(i["place"].replace(", corner", " in a corner") for i in group).most_common(2)
        samples, seen = [], set()
        for incident in sorted(group, key=lambda i: -i["lost"]):
            if incident["island"] not in seen and len(samples) < 3:
                seen.add(incident["island"])
                samples.append(f"{incident['island']} {incident['id']} {incident['profile']}#{incident['seed']} t{incident['tick']:.0f} ({incident['at']})")
        table.append([number, f"**{key[0]}**: {key[1]}", *(text(1000.0 * count[key] / length) for count, length in zip(counts, blocks)), len(group), len({i['island'] for i in group}),
                      text(sum(i["lost"] for i in group) / len(group)), ", ".join(f"{place} {100 * count // len(group)} %" for place, count in places), "; ".join(samples)])
    show(f"The {top} most frequent causes in {last.name} (per 1000 blocks on foot, first finding of each incident)",
         ["#", "Cause", *(state.name for state in states), "Count", "Islands", "Lost ticks each", "Where", "Samples (island, trip, player#seed, tick, place)"], table)


def compare(old, new, top):
    """The same ways in two states: is a difference more than chance, which ways are lost, and which take longer."""
    sides = [{(w["profile"], w["island"], w["id"], w["leg"], w["seed"]): w for w in state.walks} for state in (old, new)]
    falls = [collections.Counter(f["profile"] for f in state.findings if f["kind"] == "fall") for state in (old, new)]
    both = sorted(sides[0].keys() & sides[1].keys())
    table, changes = [], []
    for profile in sorted({key[0] for key in both}):
        pairs = [(key, sides[0][key], sides[1][key]) for key in both if key[0] == profile]
        ways = collections.defaultdict(list)
        for key, before, after in pairs:
            if before["outcome"] == after["outcome"] == "arrived":
                ways[key[:4]].append((after["ticks"] - before["ticks"], before["ticks"]))
        total = sum(ticks for runs in ways.values() for _, ticks in runs) or 1.0
        change = sum(more for runs in ways.values() for more, _ in runs)
        # Over the seeds of each way: with one seed there is nothing to tell chance from.
        spread = sum(statistics.variance([more for more, _ in runs]) * len(runs) for runs in ways.values() if len(runs) > 1) ** 0.5
        chance = f"{100 * spread / total:.2f}" if any(len(runs) > 1 for runs in ways.values()) else "one seed"
        arrived = [sum(walk["outcome"] == "arrived" for walk in side) for side in ([p[1] for p in pairs], [p[2] for p in pairs])]
        same = sum(before["outcome"] == after["outcome"] and before["ticks"] == after["ticks"] for _, before, after in pairs)
        table.append([profile, len(pairs), " -> ".join(map(str, arrived)), f"{100 * change / total:+.2f}", chance, same, f"{falls[0][profile]} -> {falls[1][profile]}",
                      " -> ".join(text(sum(walk["hurt"] for walk in side)) for side in ([p[1] for p in pairs], [p[2] for p in pairs]))])
        changes += [(statistics.mean(more for more, _ in runs), key, runs) for key, runs in ways.items()]
    show(f"Way by way, {old.name} -> {new.name}", ["Player", "Walks in both", "Arrived", "Ticks %", "+- %", "Same tick for tick", "Falls (all walks)", "Ticks in harm"], table)
    samples = {key[:4]: sides[0][key] for key in both}
    show(f"The {top} ways that lose most time in {new.name} (mean over the seeds)", ["Player", "Way", "Ticks more", "Of", "Seeds", "From -> to"],
         [[key[0], f"{key[1]} {key[2]} leg {key[3]}", f"{more:+.0f}", text(statistics.mean(ticks for _, ticks in runs)), len(runs), f"{samples[key]['start']} -> {samples[key]['goal']}"]
          for more, key, runs in sorted(changes, key=lambda change: -change[0])[:top] if more > 0])
    lost = [key for key in both if (sides[0][key]["outcome"] == "arrived") != (sides[1][key]["outcome"] == "arrived")]
    if lost:
        show("Walks that arrive in only one of them", ["Player", "Way", "Seed", "From -> to", old.name, new.name],
             [[key[0], f"{key[1]} {key[2]} leg {key[3]}", key[4], f"{sides[0][key]['start']} -> {sides[0][key]['goal']}", outcome(sides[0][key]), outcome(sides[1][key])] for key in lost])


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--top", type=int, default=20)
    parser.add_argument("--profiles", default="", help="only these players, e.g. p1,p1w")
    parser.add_argument("--history", help="adds the last state's numbers (P1 on foot and with warps) to this table")
    parser.add_argument("states", nargs="+")
    options = parser.parse_args()
    states = [State(*state.split("=", 1)) for state in options.states]
    wanted = set(filter(None, options.profiles.split(",")))
    if wanted:
        states = [state.of(lambda row: row["profile"] in wanted) for state in states]
    foot, warps = [state.of(lambda row: row["profile"] == "p1") for state in states], [state.of(lambda row: row["profile"] == "p1w") for state in states]
    for title, group in (("P1 on foot", foot), ("P1 with warps", warps)):
        if any(state.walks for state in group):
            values = [numbers(state) for state in group]
            show(title, ["", *(state.name for state in group)], [[name, *(text(value[name]) for value in values)] for name in values[0]])
    if len(states) > 1:
        compare(states[0], states[-1], options.top)
    causes(foot, options.top)
    if warps[-1].walks:
        causes(warps, max(5, options.top // 2))
    profiles = sorted({w["profile"] for w in states[-1].walks})
    table = []
    for profile in profiles:
        group = [numbers(state.of(lambda row, name=profile: row["profile"] == name)) for state in states]
        table.append([profile, int(group[-1]["walks"]), *(" / ".join(text(value[name]) for value in group) for name in ("arrived %", "ticks / best", "incidents per 100", "up-down stutter per 100", "speed dips per 100", "standing % of ticks", "falls per 1000", "keys per second"))])
    show("By player (" + " / ".join(state.name for state in states) + ")", ["Player", "Walks", "Arrived %", "Ticks / best", "Incidents per 100", "Up-down per 100", "Dips per 100", "Standing %", "Falls per 1000", "Keys per s"], table)
    table = []
    for island in sorted({w["island"] for w in states[-1].walks}):
        group = [numbers(state.of(lambda row, name=island: row["island"] == name)) for state in foot]
        top = collections.Counter(merged(i["cause"]) for i in foot[-1].incidents if i["island"] == island and i["kind"] not in FAIR).most_common(1)
        table.append([island, int(group[-1]["walks"]), *(" / ".join(text(value[name]) for value in group) for name in ("arrived %", "ticks / best", "incidents per 100", "up-down stutter per 100", "falls per 1000")), top[0][0] if top else "-"])
    show("By island, P1 on foot", ["Island", "Walks", "Arrived %", "Ticks / best", "Incidents per 100", "Up-down per 100", "Falls per 1000", "Most frequent cause now"], table)
    table = []
    texts = collections.Counter(verdict(walk) for walk in foot[-1].walks + warps[-1].walks if walk["outcome"] != "arrived")
    for text_, _ in texts.most_common():
        row = [text_]
        for group in (foot, warps):
            for state in group:
                row.append(sum(1 for walk in state.walks if walk["outcome"] != "arrived" and verdict(walk) == text_))
        table.append(row)
    names = [state.name for state in states]
    show("Walks that did not arrive, by what the walker's own search says with the whole map in view",
         ["", *(f"{name} on foot" for name in names), *(f"{name} with warps" for name in names)], table)
    table = []
    for state in (foot[-1], warps[-1]):
        groups = collections.defaultdict(list)
        for walk in state.walks:
            if walk["outcome"] != "arrived":
                groups[outcome(walk)].append(walk)
        for how, group in sorted(groups.items(), key=lambda item: -len(item[1]))[:8]:
            samples = {w["island"]: f"{w['island']} {w['id']} leg {w['leg']} ({w['start']} -> {w['goal']}): {w['outcome'][:170]}" for w in group}
            table.append([group[0]["profile"], how, len(group), len(samples), "; ".join(list(samples.values())[:3])])
    show(f"Walks that did not arrive in {states[-1].name}", ["Player", "How", "Count", "Islands", "Samples"], table)
    if options.history:
        new = not os.path.exists(options.history)
        with open(options.history, "a", encoding="utf-8") as handle:
            for state in (foot[-1], warps[-1]):
                if state.walks:
                    values = numbers(state)
                    if new:
                        handle.write("state\tplayer\t" + "\t".join(values) + "\n")
                        new = False
                    handle.write(f"{state.name}\t{state.walks[0]['profile']}\t" + "\t".join(text(value) for value in values.values()) + "\n")


if __name__ == "__main__":
    sys.exit(main())
