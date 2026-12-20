#!/usr/bin/env python3
"""Report of a mining sim run (scripts/sim-autotest.sh with XCLIPSEN_SIM_SCENARIO=mining).

Reads the client log and prints the server's run statistics ([MiningSim] RUN: blocks per family, blocks/min, Mithril
Powder, Titanium, Tasty Mithril, idle time, break times against the expected ticks), the scripted miner's client-side
view ([AutoTest] RUN client ...), the event chat lines and the regeneration delays from the [MiningSim] REGEN trace.

Usage: python3 -I scripts/sim-mining-report.py <client.log>
"""
import re
import sys
from collections import Counter

RUN = re.compile(r"\[MiningSim\] RUN (.*)$")
CLIENT = re.compile(r"\[AutoTest\] RUN (client .*)$")
CHAT = re.compile(r"\[MiningSim\] CHAT (.*)$")
REGEN = re.compile(r"\[MiningSim\] REGEN (\S+) at .* after=(\d+)t")
TITANIUM = re.compile(r"\[MiningSim\] TITANIUM at ")
VEIN_START = re.compile(r"\[MiningSim\] START (vein .*)$")
BREAK = re.compile(r"\[MiningSim\] BREAK (\S+) (\S+) at .* required=(\d+)t observed=(\d+)t carried=(\d+) resumed=(\d+) spread=(\d+)")
MINER = re.compile(r"\[AutoTest t=\d+\] miner (\S+) \(requested")
FORMATTING = re.compile(r"§.")


def main() -> int:
    if len(sys.argv) != 2:
        print(__doc__.strip().splitlines()[-1], file=sys.stderr)
        return 2
    run_lines: list[str] = []
    client_lines: list[str] = []
    chat: list[str] = []
    regen = Counter()
    titanium_spawned = 0
    vein_start = ""
    breaks = Counter()
    miner = "?"
    with open(sys.argv[1], encoding="utf-8", errors="replace") as log:
        for line in log:
            if match := RUN.search(line):
                # Only the last summary counts (the auto test logs one at its end; /hlt mining stats may log more).
                if match.group(1).startswith("summary"):
                    run_lines = []
                run_lines.append(match.group(1))
            elif match := CLIENT.search(line):
                client_lines.append(match.group(1))
            elif match := CHAT.search(line):
                chat.append(FORMATTING.sub("", match.group(1)))
            elif match := REGEN.search(line):
                regen[int(match.group(2))] += 1
            elif TITANIUM.search(line):
                titanium_spawned += 1
            elif match := VEIN_START.search(line):
                vein_start = match.group(1)
            elif match := BREAK.search(line):
                breaks[(match.group(2), int(match.group(3)), int(match.group(4)))] += 1
            elif match := MINER.search(line):
                miner = match.group(1)

    print(f"Mining sim run (miner {miner})")
    if not run_lines:
        print("  no [MiningSim] RUN summary in the log (the run did not finish?)")
    if vein_start:
        print(f"  at the start: {vein_start}")
    for line in run_lines:
        print(f"  {line}")
    for line in client_lines:
        print(f"  {line}")
    if breaks:
        print("  break trace (block, expected, observed server ticks):")
        for (block, required, observed), count in sorted(breaks.items()):
            print(f"    {block} expected={required}t observed={observed}t x{count}")
    if regen:
        delays = ", ".join(f"{delay}t x{count}" for delay, count in sorted(regen.items()))
        print(f"  regenerated {sum(regen.values())} ores after {delays}")
    if titanium_spawned:
        print(f"  {titanium_spawned} mined Mithril turned into Titanium")
    for line in chat:
        print(f"  chat: {line}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
