#!/usr/bin/env python3
"""Judges the fixed trips of the travel simulation (scripts/sim-travel.sh) from their client.log: per trip and in total
the pass numbers and which of them miss their limit, and two runs side by side.

Usage: scripts/sim-travel-report.py [--compare <client.log>[,<client.log>...]] <client.log> [<client.log> ...]

Several logs are one run: one per island, or more of the same island as further repeats of its trips. Profiles are judged
apart, however they are spread over the logs. Logs of the walker's trips from before this script (`[Trips ...]` of
scripts/sim-walker.sh) work too, without the numbers they do not hold.

LIMITS hold for every trip, except where the trip itself is a disturbance; the style of the way (STYLE) is judged over
all trips. RULES are the extra rules of single trips (last column of the lists in src/testmod/resources/xclipsen_testmod_trips).
"""
import argparse
import math
import re
import statistics
import sys

STILL = 0.03  # blocks per tick: slower is standing
CHAIN = 25  # clicks at most this many ticks apart belong to one chain
AT_REST = 0.5  # degrees per tick: a camera turning less rests
PUSH_TICKS = 60  # a fall this soon after a push is the push's
MOVING = 0.1
ASIDE = 45.0  # degrees between the movement on the ground and the view: more is walking where nobody looks
START_TICKS = 15  # after the first step: the start of a trip

LIMITS = """arrived; time <= 1.25 x the best with the same warps; no unplanned fall over 2 blocks; standing <= 5 % of the ticks and
never over 10 t; replans <= 1 per 100 blocks; missed warps < 2 % (over all trips); no damage; no exit, pad or lift touched"""
# Name, limit, low, high: over all trips.
STYLE = [("before", "median 0 t standing before a warp click", None, 0), ("walk", "walked share of the blocks >= 60 %", 60, None),
         ("keys", "key changes <= 5 per second", None, 5), ("rest", "camera at rest 30 to 80 % of the moving ticks", 30, 80),
         ("turn", "largest camera turn <= 40 deg per tick", None, 40)]
RULES = {
    "stop": "blocks beside the goal at rest", "turnback": "ticks moving back", "corner": "slowest corner, % of the sprint speed",
    "wall": "longest wall contact, ticks", "stalls": "stalls", "replans": "replans", "time": "x the best time", "falls": "unplanned falls",
    "jumps": "jumps", "autostepjumps": "jumps with Autostep on", "drop": "deepest planned fall", "still": "longest standing, ticks",
    "way": "x the shortest way", "water": "ticks in water", "lava": "closest lava at a run, blocks", "dodge": "longest standing, ticks",
    "lavaticks": "ticks in lava", "lavafalls": "times it got into lava", "health": "lowest health, %",
    "ticks": "ticks to the goal; also for a way the best time does not know",
    "giveup": "ticks until it gives up", "resume": "ticks until it moves again after a refusal or lag back",
    "replan": "ticks from the push to the new plan", "chain": "median ticks between chained clicks", "walk": "walked share, %",
    "elsewhere": "warps that landed elsewhere", "samewarp": "refused warps tried again",
    "held": "share of the stay on the stand's ground, %", "air": "lowest air on a stand, ticks", "ahead": "blocks from the feet to the bobber",
}

STAMP = r"\[Trips t=(\d+)\] "
TICK = re.compile(STAMP + r"TICK (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) slot=(\d+) ground=(\d) fall=(\S+) click=(-?\d+)"
                          r"(?: wall=(\d) water=(\d) lava=(\S+) hp=(\S+)(?: inlava=(\d))?)?")
BEGIN = re.compile(STAMP + r"TRIP (\S+) begin (\S+) -> (\S+)(?: foot=(\d) limit=\d+ rules=(\S+) name=(.*))?")
END = re.compile(STAMP + r"TRIP (\S+) end (.+?) ticks=(\d+) walked=(\S+) (.*)")
START = re.compile(r"\[Trips\] START (?:island=(\S+) profile=(\S+) seed=(\S+) repeats=(\d+) trips=(\S*))?")
REF = re.compile(r"\[Trips\] REF (\S+) (.*)")
BEST = re.compile(r"\[Trips\] BEST (\S+) (.*)")
REST = re.compile(STAMP + r"REST (\S+) (.*)")
WARPED = re.compile(STAMP + r"WARPED (\S+) (.*)")
FELL = re.compile(STAMP + r"FELL (\S+) (\S+) planned=(\d)")
SIM = re.compile(STAMP + r"SIM (\S+)")
PAD = re.compile(STAMP + r"PAD (\S+) (\S+) at=\S+ to=(.*)")
STAND = re.compile(STAMP + r"(?:STOOD|BOBBER) (\S+) (.*)")
EVENT = re.compile(STAMP + r"EVENT (\S+) ?(\S*)")


def wrap(degrees):
    return (degrees + 180.0) % 360.0 - 180.0


def fields(text):
    return dict(part.split("=", 1) for part in text.split() if "=" in part)


def median(values):
    return statistics.median(values) if values else None


class Run:
    """One time through one trip."""

    def __init__(self, key):
        self.key = key
        self.trip, _, self.number = key.partition("#")
        self.route = self.name = ""
        self.rules, self.ticks, self.warps, self.falls, self.sims, self.events = [], [], [], [], [], []
        self.foot = False
        self.outcome, self.length, self.walked, self.counts = None, 0, 0.0, {}
        self.ref, self.best, self.rest, self.stand = {}, {}, {}, {}
        self.has_warps = False
        self.pad = None  # an exit or lift it touched, as text


def read(paths):
    """Every run of the logs, by (island, trip#number), and the profile; with several of them the island is "<island> <profile>"."""
    runs, order, profiles, wanted, repeats = {}, [], [], [], {}
    for path in paths:
        island, current, earlier, finished = ("?", ""), None, 0, True

        def run(key):
            trip, _, number = key.partition("#")
            key = f"{trip}#{int(number or 1) + earlier}"
            place = (island, key)
            if place not in runs:
                runs[place] = Run(key)
                order.append(place)
            return runs[place]

        with open(path, encoding="utf-8", errors="replace") as handle:
            for line in handle:
                if "[Trips" not in line:
                    continue
                if match := TICK.search(line):
                    g = match.groups()
                    run(g[1]).ticks.append(dict(
                        t=int(g[0]), x=float(g[2]), y=float(g[3]), z=float(g[4]), yaw=float(g[5]), pitch=float(g[6]), keys=g[7], phase=g[8],
                        ground=g[10] == "1", click=int(g[12]), wall=g[13] == "1", water=g[14] == "1", lava=float(g[15] or 9), hp=float(g[16] or 0), inlava=g[17] == "1"))
                elif match := BEGIN.search(line):
                    current = run(match[2])
                    current.route = f"{match[3]}>{match[4]}"
                    current.foot, current.name = match[5] == "1", match[7] or ""
                    current.rules = [] if match[6] in (None, "-") else match[6].split(";")
                elif match := END.search(line):
                    ended = run(match[2])
                    ended.outcome, ended.length, ended.walked, ended.counts = match[3].replace("_", " "), int(match[4]), float(match[5]), fields(match[6])
                elif match := REF.search(line):
                    run(match[1]).ref = fields(match[2])
                elif match := BEST.search(line):
                    run(match[1]).best = fields(match[2])
                elif match := REST.search(line):
                    run(match[2]).rest = fields(match[3])
                elif match := STAND.search(line):
                    run(match[2]).stand.update(fields(match[3]))
                elif match := WARPED.search(line):
                    run(match[2]).warps.append(fields(match[3]))
                elif match := FELL.search(line):
                    run(match[2]).falls.append((int(match[1]), float(match[3]), match[4] == "1"))
                elif match := PAD.search(line):
                    run(match[2]).pad = f"steps on the {match[3]} to {match[4].strip()}"
                elif match := SIM.search(line):
                    if current:
                        current.sims.append((int(match[1]), match[2]))
                elif match := EVENT.search(line):
                    if current:
                        current.events.append((int(match[1]), match[2], match[3]))
                elif match := START.search(line):
                    if match[1]:
                        island, finished = (match[1], "P" + match[2][1:].lower()), False
                        if island[1] not in profiles:
                            profiles.append(island[1])
                        earlier = repeats.get(island, 0)
                        repeats[island] = earlier + int(match[4])
                        wanted += [(island, f"{trip}#{n}") for n in range(earlier + 1, repeats[island] + 1) for trip in match[5].split(",") if trip]
                    else:
                        island = ("glacite", "")
                elif "[Trips] FINISHED" in line:
                    finished = True
        if not finished:
            print(f"{path}: the run ended before its last trip")
    for place in wanted:
        if place not in runs:
            runs[place] = Run(place[1])
            order.append(place)
    return [((" ".join(place[0]).strip() if len(profiles) > 1 else place[0][0], place[1]), runs[place]) for place in order], ", ".join(profiles)


def measure(run):
    """The pass numbers of one run; None where the log does not tell."""
    rows = [row for row in run.ticks if row["phase"] not in ("COAST", "STAND")]
    result = dict(arrived=run.outcome == "arrived", ticks=run.length, outcome=run.outcome or "missing", walked=run.walked)
    steps = []
    before = None
    for row in rows:
        jump = before is not None and (abs(row["x"] - before["x"]) > 2.5 or abs(row["z"] - before["z"]) > 2.5)
        if before is None or jump or row["t"] != before["t"] + 1:
            steps.append(None)
        else:
            steps.append((row["x"] - before["x"], row["z"] - before["z"]))
        before = row
    speeds = [math.hypot(*step) if step else None for step in steps]
    still = [speed is not None and speed < STILL and row["ground"] for speed, row in zip(speeds, rows)]
    first = next((i for i, speed in enumerate(speeds) if speed is not None and speed >= STILL), len(rows))
    longest = current = 0
    for flag in still[first:]:
        current = current + 1 if flag else 0
        longest = max(longest, current)
    result["start"] = first
    result["still"] = 100.0 * sum(still[first:]) / max(1, len(rows) - first)
    result["longest"] = longest

    best = float(run.best.get("same", -1))
    result["time"] = run.length / best if best > 0 and result["arrived"] else None
    way = float(run.ref.get("way", -1))
    result["way"] = run.walked / way if way > 0 and run.foot and result["arrived"] else None

    pushes = [tick for tick, kind in run.sims if kind == "PUSHED"]
    bad = [fall for fall in run.falls if not fall[2] and not any(0 <= fall[0] - push <= PUSH_TICKS for push in pushes)]
    result["falls"], result["deepest"] = len(bad), max((fall[1] for fall in bad), default=0.0)
    result["drop"] = max((fall[1] for fall in run.falls if fall[2]), default=0.0)
    # The plan of the first ticks, once the walker has read the player's attributes, is the first plan.
    result["replans"] = sum(1 for tick, kind, _ in run.events if kind == "REPLAN" and rows and tick > rows[0]["t"] + 2)
    result["stalls"] = sum(1 for _, kind, _ in run.events if kind == "STALL")

    warps = run.warps or old_warps(run, rows, speeds)
    refused = sum(1 for _, kind in run.sims if kind == "REFUSED")
    result["clicks"] = len(warps)
    result["landed"] = sum(1 for warp in warps if int(warp["land"]) >= 0)
    result["missed"] = max(0, len(warps) - result["landed"] - refused)
    result["before"] = [int(warp["still"]) for warp in warps]
    result["answers"] = [int(warp["answer"]) for warp in warps if int(warp.get("answer", -1)) >= 0]
    flown = 0.0
    for warp in warps:
        if "from" in warp and warp["to"] != "-":
            a, b = ([float(value) for value in warp[end].split(",")] for end in ("from", "to"))
            flown += math.hypot(a[0] - b[0], a[2] - b[2])
    if not run.warps:
        flown = sum(math.hypot(b["x"] - a["x"], b["z"] - a["z"]) for a, b, step in zip(rows, rows[1:], steps[1:]) if step is None)
    result["flown"] = flown
    clicks = [int(warp["click"]) for warp in warps]
    result["gaps"] = [b - a for a, b in zip(clicks, clicks[1:]) if b - a <= CHAIN]
    result["elsewhere"] = sum(1 for _, kind, detail in run.events if kind in ("WARP", "AOTV") and detail == "elsewhere")
    result["samewarp"] = same_warps(run, rows, warps)

    keys = [(a["keys"], b["keys"]) for a, b in zip(rows, rows[1:]) if b["t"] == a["t"] + 1]
    result["keys"], result["keyticks"] = sum(1 for a, b in keys if a != b), len(keys)
    result["jumps"] = sum(1 for a, b in keys if "J" in b and "J" not in a)
    turns = [max(abs(wrap(b["yaw"] - a["yaw"])), abs(b["pitch"] - a["pitch"])) for a, b in zip(rows, rows[1:])]
    moving = [turn for turn, speed in zip(turns, speeds[1:]) if speed is not None and speed >= MOVING]
    result["resting"], result["moving"] = sum(1 for turn in moving if turn < AT_REST), len(moving)
    result["turn"] = max(turns, default=0.0)
    aside = [bool(step and row["ground"] and math.hypot(*step) >= MOVING and abs(wrap(math.degrees(math.atan2(-step[0], step[1])) - row["yaw"])) > ASIDE)
             for row, step in zip(rows, steps)]
    result["aside"], result["asidestart"], result["asidelong"] = sum(aside), sum(aside[first:first + START_TICKS]), stretch(aside)
    result["damage"] = sum(max(0.0, a["hp"] - b["hp"]) for a, b in zip(rows, rows[1:]))

    sprint = float(run.ref.get("run", 0)) or None
    result["corner"] = corner(steps, speeds, sprint, len(rows))
    result["wall"] = stretch(row["wall"] and speed is not None for row, speed in zip(rows, speeds))
    result["water"] = sum(1 for row in rows if row["water"])
    result["lava"] = min((row["lava"] for row, speed in zip(rows, speeds) if sprint and speed and speed >= sprint / 2), default=9.0)
    result["lavaticks"] = sum(1 for row in rows if row["inlava"])
    result["lavafalls"] = lava_falls(rows)
    result["health"] = lowest_health(rows)
    result["turnback"] = turn_back(run, steps)
    result["stop"] = float(run.rest["off"]) if "off" in run.rest else None
    result["resume"] = resume(run, rows, speeds)
    # Without a new plan the old one still held (a trip that did not arrive has failed already): 0 ticks.
    result["replan"] = max((min((tick - push for tick, kind, _ in run.events if kind == "REPLAN" and tick >= push), default=0) for push in pushes), default=0)
    # A stay that never came to its end is one that failed.
    result.update((name, float(run.stand.get(name, -1))) for name in ("held", "air", "ahead"))
    result["autostep"] = float(run.ref.get("step", 0)) >= 1.0
    return result


def old_warps(run, rows, speeds):
    """Warp clicks of a log without WARPED lines: a new click tick, landed when the position jumps before the next one."""
    warps, last, still = [], rows[0]["click"] if rows else -1, 0
    for row, speed in zip(rows, speeds):
        if row["click"] < 0 <= last and warps and int(warps[-1]["click"]) == last:
            warps.pop()  # The crosshair guard dropped it: never sent.
        if speed is None and warps and int(warps[-1]["land"]) < 0 and row is not rows[0]:
            warps[-1].update(land=str(row["t"]), answer=str(row["t"] - int(warps[-1]["click"])))
        if row["click"] >= 0 and row["click"] != last:
            warps.append(dict(click=str(row["click"]), still=str(still), land="-1", answer="-1", to="-"))
        last = row["click"]
        still = still + 1 if speed is not None and speed < STILL else 0
    return warps


def same_warps(run, rows, warps):
    """Warps clicked again from the same place in the same direction after they did nothing."""
    looks = {row["t"]: row for row in rows}
    again = 0
    for a, b in zip(warps, warps[1:]):
        first, second = looks.get(int(a["click"])), looks.get(int(b["click"]))
        if int(a["land"]) >= 0 or not first or not second:
            continue
        near = math.dist((first["x"], first["y"], first["z"]), (second["x"], second["y"], second["z"])) < 1.5
        again += near and abs(wrap(first["yaw"] - second["yaw"])) < 3 and abs(first["pitch"] - second["pitch"]) < 3
    return again


def corner(steps, speeds, sprint, count):
    """The slowest three ticks in a bend, in % of the sprint speed, between the start and the last blocks."""
    if not sprint:
        return None
    fast = next((i for i, speed in enumerate(speeds) if speed and speed >= 0.9 * sprint), count)
    slowest = None
    for i in range(fast + 1, count - 10):
        window = range(i - 1, i + 2)
        if any(steps[j] is None or speeds[j] < STILL for j in window):
            continue
        headings = [math.degrees(math.atan2(steps[j][1], steps[j][0])) for j in window]
        if abs(wrap(headings[2] - headings[0])) < 10:
            continue
        mean = sum(speeds[j] for j in window) / 3
        slowest = mean if slowest is None else min(slowest, mean)
    return 100.0 if slowest is None else 100.0 * slowest / sprint


def stretch(flags):
    longest = current = 0
    for flag in flags:
        current = current + 1 if flag else 0
        longest = max(longest, current)
    return longest


def lava_falls(rows):
    """Times the body got into lava; bobbing out of it and back without solid ground in between is one time."""
    falls, dry = 0, True
    for row in rows:
        if row["inlava"]:
            falls += dry
            dry = False
        elif row["ground"]:
            dry = True
    return falls


def lowest_health(rows):
    """The lowest health in % of the full one the trip begins with; the first ticks may still show what was left before it."""
    healths = [row["hp"] for row in rows]
    full = max(healths, default=0.0)
    return 100.0 * min(healths[healths.index(full):]) / full if full > 0 else None


def turn_back(run, steps):
    """Ticks moving against the straight line from start to goal."""
    if ">" not in run.route:
        return None
    a, b = ([float(value) for value in end.split(",")] for end in run.route.split(">"))
    dx, dz = b[0] - a[0], b[2] - a[2]
    length = math.hypot(dx, dz) or 1.0
    return sum(1 for step in steps if step and (step[0] * dx + step[1] * dz) / length < -0.05)


def resume(run, rows, speeds):
    """The longest time from a refusal or lag back until the feet move again."""
    longest = 0
    for tick, kind in run.sims:
        if kind not in ("REFUSED", "LAGBACK"):
            continue
        later = next((row["t"] for row, speed in zip(rows, speeds) if row["t"] > tick and speed is not None and speed >= MOVING), None)
        longest = max(longest, (later if later is not None else rows[-1]["t"]) - tick - 1 if rows else 0)
    return longest


def checks(run, m):
    """What this run misses, as short texts: the limits of every trip, then its own rules."""
    rules = [re.fullmatch(r"(\w+)(<=|>=|=)(\S+)", rule).groups() for rule in run.rules]
    named = {name for name, _, _ in rules}
    if run.outcome is None:
        return ["missing"]
    if run.pad:
        return [run.pad]
    failed = []
    if ("outcome", "=", "stops") in rules:
        if run.outcome not in ("gave up", "stuck"):
            failed.append(run.outcome + " instead of giving up")
        if m["falls"] and "falls" not in named:
            failed.append(f"{m['falls']} falls to {m['deepest']:.0f}")
        if m["damage"] > 0:
            failed.append(f"damage {m['damage']:.0f}")
    else:
        if not m["arrived"]:
            return [m["outcome"]] + ([f"{m['falls']} falls"] if m["falls"] else [])
        disturbed = bool(run.sims) or named & {"dodge"}
        if m["time"] is None:
            if run.ref and "ticks" not in named and not disturbed:
                failed.append("no best time")
        elif m["time"] > 1.25 and "time" not in named and not disturbed:
            failed.append(f"time x{m['time']:.2f}")
        if m["falls"] and "falls" not in named:
            failed.append(f"{m['falls']} falls to {m['deepest']:.0f}")
        if m["longest"] > 10 and not named & {"still", "dodge", "resume"}:
            failed.append(f"stands {m['longest']} t")
        elif m["still"] > 5 and "still" not in named and not disturbed:
            failed.append(f"stands {m['still']:.0f} %")
        if m["replans"] > max(1, m["walked"] / 100) and "replans" not in named and not disturbed:
            failed.append(f"{m['replans']} replans")
        if m["damage"] > 0 and "health" not in named and not any(kind == "PUSHED" for _, kind in run.sims):
            failed.append(f"damage {m['damage']:.0f}")
    values = dict(m, giveup=m["ticks"], dodge=m["longest"], still=m["longest"], chain=median(m["gaps"]), walk=share(m),
                  autostepjumps=m["jumps"] if m["autostep"] else 0, drop=m["drop"] + 0.5)
    for name, how, limit in rules:
        if name == "outcome":
            continue
        value, bound = values[name], float(limit)
        if value is None:
            continue
        if not (value <= bound if how == "<=" else value >= bound if how == ">=" else value == bound):
            failed.append(f"{name} {values[name] - (0.5 if name == 'drop' else 0):.4g} (limit {how.strip('=') or '='}{limit})")
    return failed


def share(m):
    total = m["walked"] + m["flown"]
    return 100.0 * m["walked"] / total if total > 0 else 100.0


def text(value, pattern="{:.0f}"):
    return "-" if value is None else pattern.format(value)


def total(runs):
    """The numbers over all trips. Style is judged on the trips without a disturbance."""
    measured = [m for _, _, m, _ in runs if m["outcome"] != "missing"]
    calm = [m for _, run, m, _ in runs if m["outcome"] != "missing" and not run.sims]
    warping = [m for _, run, m, _ in runs if m["outcome"] != "missing" and not run.sims and not run.foot]
    goals = [(run, m) for _, run, m, _ in runs if "outcome=stops" not in run.rules]
    ratios = [m["time"] for m in calm if m["time"]]
    clicks, missed = sum(m["clicks"] for m in measured), sum(m["missed"] for m in measured)
    walked, flown = sum(m["walked"] for m in warping), sum(m["flown"] for m in warping)
    return dict(
        runs=len(runs), passed=sum(1 for _, _, _, failed in runs if not failed), goals=len(goals), arrived=sum(m["arrived"] for _, m in goals),
        ticks=sum(m["ticks"] for _, m in goals if m["arrived"]), time=median(ratios), falls=sum(m["falls"] for m in measured),
        still=100.0 * sum(m["still"] * m["ticks"] / 100 for m in calm) / max(1, sum(m["ticks"] for m in calm)),
        longest=max((m["longest"] for m in calm), default=0), replans=100.0 * sum(m["replans"] for m in calm) / max(1.0, sum(m["walked"] for m in calm)),
        start=median([m["start"] for m in calm]), waits=max((m["start"] for m in calm), default=0),
        dropped=sum(int(run.counts.get("dropped", 0)) for _, run, _, _ in runs),
        setbacks=sum(int(run.counts.get("setbacks", 0)) for _, run, _, _ in runs),
        clicks=clicks, missed=100.0 * missed / clicks if clicks else 0.0, before=median([v for m in measured for v in m["before"]]),
        answer=median([v for m in measured for v in m["answers"]]), walk=100.0 * walked / (walked + flown) if walked + flown else None,
        keys=20.0 * sum(m["keys"] for m in calm) / max(1, sum(m["keyticks"] for m in calm)),
        rest=100.0 * sum(m["resting"] for m in calm) / max(1, sum(m["moving"] for m in calm)), turn=max((m["turn"] for m in calm), default=0.0),
        aside=sum(m["aside"] for m in calm), asidestart=sum(m["asidestart"] for m in calm), asidelong=max((m["asidelong"] for m in calm), default=0),
        moving=sum(m["moving"] for m in calm),
        damage=sum(m["damage"] for m in measured), chain=median([v for m in calm for v in m["gaps"]]))


HEAD = (f"{'trip':<5} {'name':<30} {'arrived':<8} {'ticks':>6} {'x best':>6} {'start':>5} {'falls':>5} {'stand%':>6} {'longest':>7} {'replans':>7} {'warps':>6} {'missed':>6} "
        f"{'before':>6} {'walk%':>5} {'keys/s':>6} {'rest%':>5} {'turn':>4} {'aside':>5} {'dmg':>4}  result")


def table(runs):
    """One line per trip, over its repeats: the worst falls, standing and turn, the median time."""
    trips = {}
    for place, run, m, failed in runs:
        trips.setdefault((place[0], run.trip), []).append((run, m, failed))
    island = None
    for (where, trip), rows in trips.items():
        if where != island:
            island = where
            print(f"\n{island}\n{HEAD}")
        measured = [m for _, m, _ in rows if m["outcome"] != "missing"]
        reasons = []
        for _, _, failed in rows:
            reasons += [reason for reason in failed if reason not in reasons]
        bad = sum(1 for _, _, failed in rows if failed)
        verdict = "ok" if not bad else ("FAIL " if len(rows) == 1 else f"FAIL {bad}/{len(rows)} ") + ", ".join(reasons[:4])
        if not measured:
            print(f"{trip:<5} {rows[0][0].name[:30]:<30} {'missing':<8}")
            continue
        ratios = [m["time"] for m in measured if m["time"]]
        clicks = sum(m["clicks"] for m in measured)
        print(f"{trip:<5} {(rows[0][0].name or rows[0][0].route)[:30]:<30} {sum(m['arrived'] for m in measured)}/{len(rows):<6} "
              f"{text(median([m['ticks'] for m in measured])):>6} {text(median(ratios), '{:.2f}'):>6} {text(median([m['start'] for m in measured])):>5} {sum(m['falls'] for m in measured):>5} "
              f"{text(statistics.mean(m['still'] for m in measured)):>6} {max(m['longest'] for m in measured):>7} {sum(m['replans'] for m in measured):>7} "
              f"{clicks:>6} {sum(m['missed'] for m in measured):>6} {text(median([v for m in measured for v in m['before']])):>6} "
              f"{text(statistics.mean(share(m) for m in measured)):>5} "
              f"{text(20.0 * sum(m['keys'] for m in measured) / max(1, sum(m['keyticks'] for m in measured)), '{:.1f}'):>6} "
              f"{text(100.0 * sum(m['resting'] for m in measured) / max(1, sum(m['moving'] for m in measured))):>5} "
              f"{text(max(m['turn'] for m in measured)):>4} {text(statistics.mean(m['aside'] for m in measured)):>5} {text(sum(m['damage'] for m in measured)):>4}  {verdict}")


def summary(name, sums):
    print(f"\n{name}: {sums['passed']} of {sums['runs']} runs pass, {sums['arrived']} of {sums['goals']} arrived in {sums['ticks']} ticks")

    def line(label, value, good):
        print(f"  {'ok  ' if good else 'FAIL'} {label}: {value}")

    line("time against the best with the same warps, median (<= 1.25)", text(sums["time"], "x{:.2f}"), sums["time"] is not None and sums["time"] <= 1.25)
    line("unplanned falls over 2 blocks (0)", sums["falls"], sums["falls"] == 0)
    line("standing on the way (<= 5 %, never over 10 t)", f"{sums['still']:.1f} %, longest {sums['longest']} t", sums["still"] <= 5 and sums["longest"] <= 10)
    line("replans per 100 blocks (<= 1)", f"{sums['replans']:.2f}", sums["replans"] <= 1)
    line("missed warps (< 2 %)", f"{sums['missed']:.1f} % of {sums['clicks']}", sums["missed"] < 2)
    for key, limit, low, high in STYLE:
        value = sums[key]
        if value is None:
            continue
        line(limit, f"{value:.1f}", (low is None or value >= low) and (high is None or value <= high))
    print(f"       ticks before the first step, median: {text(sums['start'])}, longest {sums['waits']}; from a click to the new position: "
          f"{text(sums['answer'], '{:.1f}')}; between chained clicks: {text(sums['chain'], '{:.1f}')}")
    print(f"       moving more than {ASIDE:.0f} deg off the view: {sums['aside']} t ({100.0 * sums['aside'] / max(1, sums['moving']):.1f} % of the moving ones), "
          f"{sums['asidestart']} t of them in the first {START_TICKS} after the first step, longest {sums['asidelong']} t")
    print(f"       clicks the walker's crosshair guard dropped (never sent, not missed): {sums['dropped']}; damage: {sums['damage']:.1f}")
    print(f"       set back by the server's own movement check: {sums['setbacks']}")


def side_by_side(old, new):
    """Ticks and result of every trip in both runs; trips of an old log match by their route."""
    def key(place, run):
        return place[0], run.trip

    earlier = {}
    for place, run, m, failed in old:
        earlier.setdefault(key(place, run), []).append((run, m, failed))
        earlier.setdefault((place[0], run.route), []).append((run, m, failed))
    print(f"\nbefore -> now\n{'trip':<14} {'ticks':>13} {'x best':>13} {'start':>9} {'aside':>12}  result")
    seen = set()
    for place, run, m, _ in new:
        if key(place, run) in seen:
            continue
        seen.add(key(place, run))
        now = [(b, c) for p, r, b, c in new if key(p, r) == key(place, run)]
        before = [(b, c) for _, b, c in earlier.get(key(place, run)) or earlier.get((place[0], run.route), [])]
        if not before:
            continue

        def cell(rows, name, pattern):
            return text(median([row[name] for row, _ in rows if row["arrived"] and row[name] is not None]), pattern)

        def verdict(rows):
            return f"{sum(1 for _, failed in rows if not failed)}/{len(rows)} ok"

        print(f"{place[0] + ' ' + run.trip:<14} {cell(before, 'ticks', '{:.0f}'):>5} -> {cell(now, 'ticks', '{:.0f}'):>5} "
              f"{cell(before, 'time', '{:.2f}'):>5} -> {cell(now, 'time', '{:.2f}'):>5} {cell(before, 'start', '{:.0f}'):>3} -> {cell(now, 'start', '{:.0f}'):>2} "
              f"{cell(before, 'aside', '{:.0f}'):>4} -> {cell(now, 'aside', '{:.0f}'):>4}  {verdict(before)} -> {verdict(now)}")


def judge(paths):
    runs, profile = read(paths)
    judged = []
    for place, run in runs:
        m = measure(run)
        judged.append((place, run, m, checks(run, m)))
    return judged, profile or "?"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("logs", nargs="+")
    parser.add_argument("--compare", help="client.log of the earlier run, comma-separated for several islands")
    arguments = parser.parse_args()
    runs, profile = judge(arguments.logs)
    if not runs:
        print("No trips in these logs.")
        return 1
    print(f"Profile {profile}. Limits: {LIMITS}")
    table(runs)
    islands = list(dict.fromkeys(place[0] for place, _, _, _ in runs))
    if len(islands) > 1:
        for island in islands:
            summary(island, total([run for run in runs if run[0][0] == island]))
    if ", " in profile:
        for name in profile.split(", "):
            summary(f"all {name}", total([run for run in runs if run[0][0].endswith(" " + name)]))
    else:
        summary("all", total(runs))
    if arguments.compare:
        old, _ = judge(arguments.compare.split(","))
        side_by_side(old, runs)
        summary("before", total(old))
    return 0


if __name__ == "__main__":
    sys.exit(main())
