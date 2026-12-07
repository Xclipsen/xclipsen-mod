#!/usr/bin/env python3
"""Summarises Hideonleaf bot runs from client logs ([AutoTest] and [HLDBG] lines) of scripts/sim-autotest.sh.

    scripts/sim-autotest-report.py build/sim-autotest/<label>/client.log [more logs ...]
    scripts/sim-autotest-report.py --json LOG ...        # one JSON object per log (for comparisons)

Each log is reported on its own; with several logs a mean +- standard deviation line per metric follows.
See docs/hideonleaf-planner.md.
"""
import json
import math
import re
import statistics
import sys

HLDBG = re.compile(r'\[HLDBG t=(-?\d+)\] (.*)')
RUN_TOTAL = re.compile(r'\[AutoTest\] RUN total runs=(\d+) time=(\S+) \((\d+)t\) kills=(\d+) kills/h=([\d.na/]+) '
                       r'fights=(\d+) lost=(\d+) hits=(\d+) falls=(\d+) fallbacks=(\d+) hops=(\d+) skips=(\d+)')
RUN_PHASES = re.compile(r'\[AutoTest\] RUN total phases (.*)')
RUN_PER_KILL = re.compile(r'\[AutoTest\] RUN total per kill avg ([\d.]+)s: (.*)')
RUN_PLANS = re.compile(r'\[AutoTest\] RUN total plans=(\d+) partial=(\d+) empty=(\d+) manaWaits=(\d+) \(([\d.]+)s\)')
FPS = re.compile(r'\[AutoTest t=\d+\] bot running (true|false) fps=(\d+)')
PLAN_RESULT = re.compile(r'^PLAN#(\d+) (complete|partial) hops=(\d+) ms=(\d+) expanded=(\d+) .*?vantages=(\d+) \((\d+) ms\)'
                         r'(?: banned=\d+)?(?: end=(\S+))?')
PREPLAN_READY = re.compile(r'^PREPLAN#(\d+) ready: (\d+) hops (complete|partial) ms=(\d+) expanded=(\d+)')
STATE = re.compile(r'^STATE (\w+) -> (\w+) after (\d+)t \((.*)\)$')
CLICKED = re.compile(r'clicked (ETHER|AOTV) after (\d+)t')
LANDED = re.compile(r'^TP landed .* deviation=([\d.]+) \+(\d+)t after click')
WALK_CELLS = re.compile(r'(\d+) walk cells')
COUNTERS = {
    'tp_failed': re.compile(r'^TP failed: no movement'),
    'aim_none': re.compile(r'^AIM none for'),
    'aim_invalid': re.compile(r'^AIM invalid at click time'),
    'edge_failed': re.compile(r'^EDGE \S+.* failed \('),
    'edge_banned': re.compile(r'^EDGE banned'),
    'landing_deviates': re.compile(r'landing deviates [\d.]+ blocks; replanning'),
    'landed_other_cell': re.compile(r'landed in .*, planned .*; replanning'),
    'walk_stalled': re.compile(r'^WALK stalled'),
    'plan_failed': re.compile(r'^PLAN failed for'),
    'direct': re.compile(r'^DIRECT \('),
    'watchdog': re.compile(r'^WATCHDOG'),
    'fall_guard': re.compile(r'^FALL '),
}


def percentile(values, fraction):
    if not values:
        return float('nan')
    ordered = sorted(values)
    position = (len(ordered) - 1) * fraction
    low = math.floor(position)
    high = math.ceil(position)
    return ordered[low] + (ordered[high] - ordered[low]) * (position - low)


def parse(path):
    result = {'log': path}
    plan_ms, plan_expanded, plan_hops, plan_ends = [], [], [], {}
    plans_complete = plans_partial = 0
    preplan_ms = []
    planning_ticks, prepare_ticks, wait_ticks, click_ticks = [], [], [], []
    walk_ticks_per_cell = []
    deviations = []
    fps = []
    counters = {key: 0 for key in COUNTERS}
    with open(path, encoding='utf-8', errors='replace') as handle:
        for line in handle:
            match = RUN_TOTAL.search(line)
            if match:
                result.update(runs=int(match.group(1)), wall=match.group(2), ticks=int(match.group(3)), kills=int(match.group(4)),
                              kills_per_hour=float(match.group(5)) if match.group(5)[0].isdigit() else float('nan'),
                              fights=int(match.group(6)), lost=int(match.group(7)), hits=int(match.group(8)), falls=int(match.group(9)),
                              fallbacks=int(match.group(10)), hops=int(match.group(11)), skips=int(match.group(12)))
                continue
            match = RUN_PHASES.search(line)
            if match:
                for part in match.group(1).split():
                    name, _, value = part.partition('=')
                    seconds = re.match(r'([\d.]+)s', value)
                    if seconds:
                        result['phase_' + name + '_s'] = float(seconds.group(1))
                continue
            match = RUN_PER_KILL.search(line)
            if match:
                result['per_kill_s'] = float(match.group(1))
                for part in match.group(2).split(' | ')[0].split():
                    name, _, value = part.partition('=')
                    seconds = re.match(r'([\d.]+)s', value)
                    if seconds:
                        result['per_kill_' + name + '_s'] = float(seconds.group(1))
                continue
            match = RUN_PLANS.search(line)
            if match:
                result.update(stat_plans=int(match.group(1)), stat_partial=int(match.group(2)), stat_empty=int(match.group(3)),
                              mana_waits=int(match.group(4)), mana_wait_s=float(match.group(5)))
                continue
            match = FPS.search(line)
            if match:
                fps.append(int(match.group(2)))
                continue
            match = HLDBG.search(line)
            if not match:
                continue
            text = match.group(2)
            for key, pattern in COUNTERS.items():
                if pattern.search(text):
                    counters[key] += 1
            match = PLAN_RESULT.search(text)
            if match:
                if match.group(2) == 'complete':
                    plans_complete += 1
                else:
                    plans_partial += 1
                plan_hops.append(int(match.group(3)))
                plan_ms.append(int(match.group(4)))
                plan_expanded.append(int(match.group(5)))
                end = match.group(8) or '-'
                plan_ends[end] = plan_ends.get(end, 0) + 1
                continue
            match = PREPLAN_READY.search(text)
            if match:
                preplan_ms.append(int(match.group(4)))
                continue
            match = STATE.search(text)
            if match:
                old, new, ticks, reason = match.group(1), match.group(2), int(match.group(3)), match.group(4)
                if old == 'PLANNING':
                    planning_ticks.append(ticks)
                elif old == 'TELEPORT_PREPARE' and new == 'TELEPORT_WAIT':
                    prepare_ticks.append(ticks)
                    clicked = CLICKED.search(reason)
                    if clicked:
                        click_ticks.append(int(clicked.group(2)))
                elif old == 'TELEPORT_WAIT':
                    wait_ticks.append(ticks)
                elif old == 'WALK' and new != 'WALK':
                    walk_ticks_per_cell.append(ticks)
                if new == 'WALK':
                    cells = WALK_CELLS.search(reason)
                    result.setdefault('_walk_cells', []).append(int(cells.group(1)) if cells else 0)
                continue
            match = LANDED.search(text)
            if match:
                deviations.append(float(match.group(1)))
    walk_cells = result.pop('_walk_cells', [])
    walk_rates = [ticks / cells for ticks, cells in zip(walk_ticks_per_cell, walk_cells) if cells > 0]
    result.update(counters)
    result.update(
        plans=len(plan_ms), plans_complete=plans_complete, plans_partial=plans_partial, plan_ends=plan_ends,
        plan_ms_p50=percentile(plan_ms, 0.5), plan_ms_p95=percentile(plan_ms, 0.95), plan_ms_max=max(plan_ms) if plan_ms else float('nan'),
        plan_expanded_p50=percentile(plan_expanded, 0.5), plan_expanded_p95=percentile(plan_expanded, 0.95),
        plan_hops_mean=statistics.fmean(plan_hops) if plan_hops else float('nan'),
        preplans=len(preplan_ms), preplan_ms_p50=percentile(preplan_ms, 0.5),
        planning_ticks_p50=percentile(planning_ticks, 0.5), planning_ticks_p95=percentile(planning_ticks, 0.95),
        teleports=len(prepare_ticks), prepare_ticks_mean=statistics.fmean(prepare_ticks) if prepare_ticks else float('nan'),
        wait_ticks_mean=statistics.fmean(wait_ticks) if wait_ticks else float('nan'),
        walks=len(walk_rates), walk_ticks_per_cell=statistics.fmean(walk_rates) if walk_rates else float('nan'),
        landing_deviation_p95=percentile(deviations, 0.95),
        fps_p50=percentile(fps, 0.5), fps_min=min(fps) if fps else float('nan'),
    )
    return result


ROWS = [
    ('kills', 'kills'), ('kills/h', 'kills_per_hour'), ('per kill s', 'per_kill_s'), ('travel/kill s', 'per_kill_travel_s'),
    ('wait/kill s', 'per_kill_wait_s'), ('hop/kill s', 'per_kill_hop_s'), ('fights', 'fights'), ('lost', 'lost'), ('falls', 'falls'),
    ('skips', 'skips'), ('hops', 'hops'), ('plans', 'plans'), ('complete', 'plans_complete'), ('partial', 'plans_partial'),
    ('plan failed', 'plan_failed'), ('plan ms p50', 'plan_ms_p50'), ('plan ms p95', 'plan_ms_p95'), ('plan ms max', 'plan_ms_max'),
    ('expanded p50', 'plan_expanded_p50'), ('expanded p95', 'plan_expanded_p95'), ('hops/plan', 'plan_hops_mean'),
    ('planning t p50', 'planning_ticks_p50'), ('planning t p95', 'planning_ticks_p95'), ('teleports', 'teleports'),
    ('prepare t', 'prepare_ticks_mean'), ('tp wait t', 'wait_ticks_mean'), ('walk t/cell', 'walk_ticks_per_cell'),
    ('direct', 'direct'), ('TP failed', 'tp_failed'), ('AIM none', 'aim_none'), ('AIM invalid', 'aim_invalid'),
    ('edge failed', 'edge_failed'), ('edge banned', 'edge_banned'), ('off landing', 'landing_deviates'),
    ('other cell', 'landed_other_cell'), ('walk stalled', 'walk_stalled'), ('watchdog', 'watchdog'),
    ('mana waits', 'mana_waits'), ('mana wait s', 'mana_wait_s'), ('fps p50', 'fps_p50'), ('fps min', 'fps_min'),
]


def number(value):
    if isinstance(value, float):
        return 'n/a' if math.isnan(value) else ('%.1f' % value if abs(value) < 1000 else '%.0f' % value)
    return str(value)


def main(argv):
    as_json = '--json' in argv
    paths = [arg for arg in argv if arg != '--json']
    if not paths:
        print(__doc__)
        return 2
    results = [parse(path) for path in paths]
    if as_json:
        for result in results:
            print(json.dumps(result, sort_keys=True))
        return 0
    for result in results:
        print('== %s' % result['log'])
        print('   ' + '  '.join('%s=%s' % (label, number(result.get(key, float('nan')))) for label, key in ROWS))
        print('   plan ends: %s' % ', '.join('%s=%d' % item for item in sorted(result['plan_ends'].items(), key=lambda kv: -kv[1])))
    if len(results) > 1:
        print('== mean +- sd over %d runs' % len(results))
        for label, key in ROWS:
            values = [r.get(key) for r in results if isinstance(r.get(key), (int, float)) and not math.isnan(r.get(key))]
            if not values:
                continue
            sd = statistics.stdev(values) if len(values) > 1 else 0.0
            print('   %-16s %10s +- %s' % (label, number(statistics.fmean(values)), number(sd)))
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
