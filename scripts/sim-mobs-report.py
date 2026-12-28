#!/usr/bin/env python3
"""Report of a mob sim run (scripts/sim-autotest.sh with XCLIPSEN_SIM_SCENARIO=mobs).

Reads the client log: the server's side ([MobSim]: kills, the player's damage; [SlayerSim]: the slayer quests) and the run's ([MobRun]: falls, stops, tick times).
Times are game time, 20 ticks a second, from the bot's first start.

Usage: python3 -I scripts/sim-mobs-report.py <client.log>
"""
import re
import statistics
import sys
from collections import Counter, defaultdict

SIM = re.compile(r"\[MobSim t=\d+\] (\S+) ?(.*)$")
RUN = re.compile(r"\[MobRun t=(\d+)\] (\S+) ?(.*)$")
KILL = re.compile(r"(.+) hits=(\d+) since=(\d+) age=\d+ at=\S+$")
SLAYER = re.compile(r"\[SlayerSim\] (\S+) ?(.*)$")
IMPACT = re.compile(r"mobs=(\d+) at=")
HURT = re.compile(r"(\S+) by (.+?) health=")
SECOND = 20


def seconds(ticks: float) -> str:
    return f"{ticks / SECOND:.1f} s"


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__.strip().splitlines()[-1], file=sys.stderr)
        return 2
    setup = start = perf = ""
    ticks = 0
    finished = False
    gaps: list[int] = []
    hits: dict[str, list[int]] = defaultdict(list)
    hurt: Counter[str] = Counter()
    hurts: Counter[str] = Counter()
    events: Counter[str] = Counter()
    falls: list[str] = []
    stops: list[str] = []
    impacts: list[int] = []
    slayer: list[str] = []
    stood = None
    still: dict[str, list[int]] = defaultdict(list)
    with open(sys.argv[1], encoding="utf-8", errors="replace") as log:
        for line in log:
            if match := SIM.search(line):
                kind, text = match.groups()
                if kind == "RUN":
                    setup = text
                elif kind == "KILL" and (kill := KILL.match(text)):
                    # The first one counts from the start of the simulation, not from a kill.
                    if hits:
                        gaps.append(int(kill[3]))
                    hits[kill[1]].append(int(kill[2]))
                elif kind == "HURT" and (blow := HURT.match(text)):
                    hurt[blow[2]] += float(blow[1])
                    hurts[blow[2]] += 1
                elif kind == "IMPACT" and (impact := IMPACT.match(text)):
                    impacts.append(int(impact[1]))
                else:
                    events["MELON without mana" if text == "without mana" else kind] += 1
            elif match := SLAYER.search(line):
                if match[1] in ("RUN", "END", "UNEXPECTED", "QUEST", "BOSS"):
                    slayer.append(f"{match[1]} {match[2]}")
            elif match := RUN.search(line):
                ticks = max(ticks, int(match[1]))
                kind, text = match[2], match[3]
                if kind == "START":
                    start = text
                elif kind == "FALL":
                    falls.append(f"t={match[1]} {text}")
                elif kind == "STOP":
                    stops.append(f"t={match[1]} {text}")
                elif kind == "STILL":
                    length, doing = text.split(" ", 1)
                    still[doing].append(int(length))
                elif kind == "STOOD":
                    stood = int(text)
                elif kind == "PERF":
                    perf = text
                elif kind == "FINISHED":
                    finished = True

    print(f"Mob sim run: {setup}")
    if not start or not ticks:
        print("The bot never started.")
        return 1
    kills = sum(map(len, hits.values()))
    hours = ticks / SECOND / 3600
    print(f"bot start: {start}; {ticks / SECOND:.0f} s of game time{'' if finished else ', NOT FINISHED'}")
    print(f"kills: {kills}, {kills / hours:.0f} per hour")
    for label, counts in sorted(hits.items(), key=lambda item: -len(item[1])):
        print(f"  {label}: {len(counts)}, {len(counts) / hours:.0f} per hour, {statistics.mean(counts):.1f} hits each")
    if gaps:
        ordered = sorted(gaps)
        print(f"time between kills: median {seconds(statistics.median(gaps))}, 90% within {seconds(ordered[int((len(ordered) - 1) * 0.9)])}, longest {seconds(ordered[-1])}")
    if impacts:
        spread = ", ".join(f"{mobs} mobs {count}x" for mobs, count in sorted(Counter(impacts).items()))
        print(f"Wither Impacts: {len(impacts)}, {len(impacts) / hours:.0f} per hour, {statistics.mean(impacts):.2f} mobs each ({spread})")
    if stood is not None:
        spells = [length for lengths in still.values() for length in lengths]
        print(f"stood still: {100 * stood / ticks:.1f} % of the time; {len(spells)} times for a quarter of a second or longer, longest {seconds(max(spells, default=0))}")
        for doing, lengths in sorted(still.items(), key=lambda item: -sum(item[1])):
            print(f"  {doing}: {len(lengths)} times, {seconds(sum(lengths))} in all, longest {seconds(max(lengths))}")
    print(f"damage taken: {sum(hurt.values()):.1f} HP (20 = a full bar), {sum(hurt.values()) / hours:.0f} per hour, died {events.pop('DIED', 0)} times")
    for label, amount in hurt.most_common():
        print(f"  {label}: {amount:.1f} in {hurts[label]} hits")
    print(f"falls over 3 blocks: {len(falls)}")
    for fall in falls[:10]:
        print(f"  {fall}")
    if slayer:
        print("slayer:")
        for line in slayer:
            print(f"  {line}")
    print(f"client tick (ms): {perf or 'not recorded'}")
    print(f"bot stops: {len(stops)}")
    for stop in stops:
        print(f"  {stop}")
    rest = ", ".join(f"{name} {count}" for name, count in sorted(events.items()) if name != "END")
    print(f"other events: {rest or 'none'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
