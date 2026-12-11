#!/usr/bin/env python3
"""Summarises bot runs from client logs of scripts/sim-autotest.sh.

    scripts/sim-autotest-report.py build/sim-autotest/<label>/client.log [more logs ...]
    scripts/sim-autotest-report.py --json LOG ...        # one JSON object per log (for comparisons)

Each log is reported on its own; with several logs a mean +- standard deviation line per metric follows.
Hideonleaf runs ([AutoTest] and [HLDBG] lines, docs/travel-planner.md) report as they always did; the hub
scenarios add their own sections when their lines are present: Spot Farming runs ([SpotFarm] lines,
docs/spot-farming.md), travel legs ([AutoTest] LEG lines) and the ghoul simulation ([MobSim] lines). See
docs/simulation.md.
"""
import json
import math
import re
import statistics
import sys

HLDBG = re.compile(r'\[HLDBG t=(-?\d+)\] (.*)')
RUN_TOTAL = re.compile(r'\[AutoTest\] RUN total runs=(\d+) time=(\S+) \((\d+)t\) kills=(\d+) kills/h=([\d.na/]+) '
                       r'fights=(\d+) lost=(\d+) (?:deflects=\d+ )?hits=(\d+) falls=(\d+) fallbacks=(\d+) hops=(\d+) skips=(\d+)')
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


# Hub scenarios (docs/spot-farming.md, docs/simulation.md).
CLOCK = re.compile(r'^\[(\d\d):(\d\d):(\d\d)\]')
MODE = re.compile(r'\[AutoTest\] mode (\w+) in the (\w+) world')
FARM_STATE = re.compile(r'\[SpotFarm\] STATE (\S+) -> (\S+) \((.*)\)\s*$')
FARM_TARGET = re.compile(r'\[SpotFarm\] TARGET (.+?) id=(-?\d+) at ')
FARM_KILL = re.compile(r'\[SpotFarm\] KILL (.+?) at \S+ after (\d+) ms, (\d+) hits')
FARM_STOP = re.compile(r'\[SpotFarm\] STOP (.*?)\s*$')
FARM_KILL_GAP = re.compile(r'; gap (\d+) ms')
FARM_PLANNER = re.compile(r'\[SpotFarm\] PLANNER routes=(\d+) superseded=(\d+) displacedByPathTime=(\d+) pathTimes=(\d+) skipped=(\d+) '
                          r'pathSuperseded=(\d+) pathRun=(\d+) requests=(\d+) results=(\d+) chainPicks=(\d+)')
FARM_HITS = re.compile(r'\[SpotFarm\] HITS sent=(\d+) dropped=(\d+) oneHitKills=(\d+) cleaveKills=(\d+) passing=(\d+) preTurns=(\d+)')
FARM_GATE = re.compile(r'multiHitTicks: (.*)$')
FARM_GATE_ITEM = re.compile(r'(\w+)=(\d+)')
FARM_BOT_TIME = re.compile(r'\[AutoTest\] RUN spotfarm: farm bot (\S+).*, bot time (\d+) s')
AUTOTEST_RUN = re.compile(r'\[AutoTest\] RUN ((?:spotfarm|travel): .*?)\s*$')
LEG = re.compile(r'\[AutoTest\] LEG (\d+)/(\d+) (\S+) -> (\S+): (ARRIVED|FAILED)(?: (.*?))? in (\d+) ticks, (\d+) teleports, (\d+) falls'
                 r'(?:, teleports (on|off))?(?:, walk (\d+) moving (\d+) released (\d+) brakes)?')
# Walk smoothness (AutoTestWalk) and the executor's walk events: off-path columns and unplanned drops, under any tag.
WALK_RUN = re.compile(r'\[AutoTest\] WALK moving=(\d+) released=(\d+) brakes=(\d+) falls=(\d+)')
WALK_OFF_PATH = re.compile(r'\] WALK off path in column')
WALK_DROP = re.compile(r'\] WALK unplanned drop')
PERF = re.compile(r'\[AutoTest\] PERF ticks=(\d+) tickMs p50=(\S+) p99=(\S+) max=(\S+) over50=(\d+) frames=(\d+) frameMs p50=(\S+) p99=(\S+)')
ANY_PLAN = re.compile(r'\] (PLAN#\d+ (?:complete|partial) .*)')
MOB_SPAWN = re.compile(r'\[MobSim\] SPAWN (Crypt Ghoul|Golden Ghoul) (\S+) id=')
MOB_DEATH = re.compile(r'\[MobSim\] DEATH (Crypt Ghoul|Golden Ghoul) (\S+) id=\S+ at .* after (\d+) ticks, (\d+) hits, killer (\S+)')
MOB_COUNTERS = {
    'vanished': re.compile(r'\[MobSim\] VANISH '),
    'put_back': re.compile(r'\[MobSim\] .* put back to its spot'),
    'spots_skipped': re.compile(r'\[MobSim\] spot .*not standable'),
}
MOB_SUPPRESSED = re.compile(r'\[MobSim\] (\d+) SPAWN/DEATH lines suppressed')
MOB_SPOTS = re.compile(r'\[MobSim\] (\d+) spots \((\d+) Crypt Ghoul, (\d+) Golden Ghoul\)')


def clock_seconds(line):
    match = CLOCK.match(line)
    if not match:
        return None
    return int(match.group(1)) * 3600 + int(match.group(2)) * 60 + int(match.group(3))


class HubLog:
    """Spot Farming, travel and ghoul lines of one log; empty sections stay out of the result."""

    def __init__(self):
        self.mode = None
        self.first_clock = None
        self.last_clock = None
        self.day_offset = 0
        self.farm_start = None
        self.farm_stop = None
        self.farm_states = {}
        self.farm_state_time = {}
        self.farm_state_since = None
        self.farm_targets = 0
        self.farm_kills = {}
        self.farm_kill_ms = []
        self.farm_kill_hits = []
        self.farm_kill_gaps_ms = []
        self.farm_kill_clock = []
        self.farm_cleave_kills = 0
        self.farm_planner = None
        self.farm_hits = None
        self.farm_first_kill = None
        self.farm_stops = {}
        self.farm_bot_seconds = None
        self.farm_hook = None
        self.run_lines = []
        self.legs = []
        self.mob_spawns = {}
        self.mob_deaths = {}
        self.mob_death_ticks = {}
        self.mob_death_hits = {}
        self.mob_player_kills = 0
        self.mob_counters = {key: 0 for key in MOB_COUNTERS}
        self.mob_suppressed = 0
        self.mob_spots = None
        self.perf = None
        self.walk = None
        self.walk_off_path = 0
        self.walk_drops = 0
        self.leg_off_path = 0
        self.leg_drops = 0

    def clock(self, line):
        seconds = clock_seconds(line)
        if seconds is None:
            return self.last_clock
        seconds += self.day_offset
        if self.last_clock is not None and seconds < self.last_clock - 43200:
            self.day_offset += 86400
            seconds += 86400
        self.last_clock = seconds
        return seconds

    def feed(self, line):
        if 'WALK ' in line:
            if WALK_OFF_PATH.search(line):
                self.walk_off_path += 1
                self.leg_off_path += 1
            elif WALK_DROP.search(line):
                self.walk_drops += 1
                self.leg_drops += 1
        if '[SpotFarm]' not in line and '[AutoTest' not in line and '[MobSim]' not in line:
            return
        now = self.clock(line)
        match = MODE.search(line)
        if match:
            self.mode = match.group(1)
            return
        if '[SpotFarm]' in line:
            self.feed_farm(line, now)
        elif '[MobSim]' in line:
            self.feed_mobs(line)
        else:
            self.feed_autotest(line)

    def feed_farm(self, line, now):
        if self.farm_start is None:
            self.farm_start = now
        match = FARM_STATE.search(line)
        if match:
            old, new = match.group(1), match.group(2)
            self.farm_states[new] = self.farm_states.get(new, 0) + 1
            if self.farm_state_since is not None and now is not None:
                state, since = self.farm_state_since
                self.farm_state_time[state] = self.farm_state_time.get(state, 0) + now - since
            self.farm_state_since = (new, now) if now is not None else None
            return
        if FARM_TARGET.search(line):
            self.farm_targets += 1
            return
        match = FARM_KILL.search(line)
        if match:
            label = match.group(1)
            self.farm_kills[label] = self.farm_kills.get(label, 0) + 1
            self.farm_kill_ms.append(int(match.group(2)))
            self.farm_kill_hits.append(int(match.group(3)))
            if '(cleave)' in line:
                self.farm_cleave_kills += 1
            gap = FARM_KILL_GAP.search(line)
            if gap:
                self.farm_kill_gaps_ms.append(int(gap.group(1)))
            if now is not None:
                self.farm_kill_clock.append(now)
            if self.farm_first_kill is None and now is not None and self.farm_start is not None:
                self.farm_first_kill = now - self.farm_start
            return
        match = FARM_PLANNER.search(line)
        if match:
            keys = ('routes', 'superseded', 'displaced', 'path_times', 'skipped', 'path_superseded', 'path_run', 'requests', 'results', 'chain_picks')
            self.farm_planner = dict(zip(keys, (int(value) for value in match.groups())))
            return
        match = FARM_HITS.search(line)
        if match:
            keys = ('sent', 'dropped', 'one_hit_kills', 'cleave_kills', 'passing', 'pre_turns')
            self.farm_hits = dict(zip(keys, (int(value) for value in match.groups())))
            gate = FARM_GATE.search(line)
            if gate:
                self.farm_hits.update(('multi_' + name, int(value)) for name, value in FARM_GATE_ITEM.findall(gate.group(1)))
            return
        match = FARM_STOP.search(line)
        if match:
            reason = match.group(1) or '-'
            self.farm_stops[reason] = self.farm_stops.get(reason, 0) + 1
            self.farm_stop = now
            if self.farm_state_since is not None and now is not None:
                state, since = self.farm_state_since
                self.farm_state_time[state] = self.farm_state_time.get(state, 0) + now - since
                self.farm_state_since = None

    def feed_mobs(self, line):
        match = MOB_SPAWN.search(line)
        if match:
            self.mob_spawns[match.group(1)] = self.mob_spawns.get(match.group(1), 0) + 1
            return
        match = MOB_DEATH.search(line)
        if match:
            kind = match.group(1)
            self.mob_deaths[kind] = self.mob_deaths.get(kind, 0) + 1
            self.mob_death_ticks.setdefault(kind, []).append(int(match.group(3)))
            self.mob_death_hits.setdefault(kind, []).append(int(match.group(4)))
            if match.group(5) != 'none':
                self.mob_player_kills += 1
            return
        match = MOB_SUPPRESSED.search(line)
        if match:
            self.mob_suppressed += int(match.group(1))
            return
        match = MOB_SPOTS.search(line)
        if match:
            self.mob_spots = (int(match.group(1)), int(match.group(2)), int(match.group(3)))
            return
        for key, pattern in MOB_COUNTERS.items():
            if pattern.search(line):
                self.mob_counters[key] += 1

    def feed_autotest(self, line):
        match = LEG.search(line)
        if match:
            self.legs.append({
                'leg': int(match.group(1)), 'of': int(match.group(2)), 'from': match.group(3), 'to': match.group(4),
                'arrived': match.group(5) == 'ARRIVED', 'reason': match.group(6) or '', 'ticks': int(match.group(7)),
                'teleports': int(match.group(8)), 'falls': int(match.group(9)), 'mode': match.group(10) or '',
                'moving': int(match.group(11) or 0), 'released': int(match.group(12) or 0), 'brakes': int(match.group(13) or 0),
                'off_path': self.leg_off_path, 'drops': self.leg_drops,
            })
            self.leg_off_path = self.leg_drops = 0
            return
        match = WALK_RUN.search(line)
        if match:
            self.walk = dict(walk_moving=int(match.group(1)), walk_released=int(match.group(2)), walk_brakes=int(match.group(3)),
                             walk_falls=int(match.group(4)))
            return
        match = PERF.search(line)
        if match:
            def value(text):
                return float('nan') if text == 'n/a' else float(text)
            self.perf = dict(perf_ticks=int(match.group(1)), tick_ms_p50=value(match.group(2)), tick_ms_p99=value(match.group(3)),
                             tick_ms_max=value(match.group(4)), ticks_over_50ms=int(match.group(5)), perf_frames=int(match.group(6)),
                             frame_ms_p50=value(match.group(7)), frame_ms_p99=value(match.group(8)))
            return
        match = FARM_BOT_TIME.search(line)
        if match:
            self.farm_hook = match.group(1)
            self.farm_bot_seconds = int(match.group(2))
        match = AUTOTEST_RUN.search(line)
        if match:
            self.run_lines.append(match.group(1))

    def result(self):
        result = {}
        if self.mode:
            result['mode'] = self.mode
        if self.walk:
            result.update(self.walk)
            result['walk_released_share'] = self.walk['walk_released'] * 100.0 / self.walk['walk_moving'] if self.walk['walk_moving'] else float('nan')
        result.update(walk_off_path=self.walk_off_path, walk_drops=self.walk_drops)
        if self.farm_start is not None or self.farm_bot_seconds is not None:
            kills = sum(self.farm_kills.values())
            bot_seconds = self.farm_bot_seconds
            if bot_seconds is None and self.farm_start is not None and self.farm_stop is not None:
                bot_seconds = self.farm_stop - self.farm_start
            result.update(
                farm_kills=kills, farm_kills_by_mob=dict(self.farm_kills), farm_targets=self.farm_targets,
                farm_bot_s=bot_seconds if bot_seconds is not None else float('nan'),
                farm_kills_per_hour=kills * 3600.0 / bot_seconds if bot_seconds else float('nan'),
                farm_first_kill_s=self.farm_first_kill if self.farm_first_kill is not None else float('nan'),
                farm_kill_ms_p50=percentile(self.farm_kill_ms, 0.5), farm_kill_hits_mean=statistics.fmean(self.farm_kill_hits) if self.farm_kill_hits else float('nan'),
                farm_stops=dict(self.farm_stops), farm_states=dict(self.farm_states), farm_state_s=dict(self.farm_state_time),
                farm_cleave_kills=self.farm_cleave_kills,
                farm_gap_ms_p50=percentile(self.farm_kill_gaps_ms, 0.5),
                # Time between kills from the log clock (whole seconds): comparable with runs older than the gap field.
                farm_gap_s_p50=percentile([b - a for a, b in zip(self.farm_kill_clock, self.farm_kill_clock[1:])], 0.5),
            )
            if self.farm_planner:
                result['farm_planner'] = self.farm_planner
            if self.farm_hits:
                result['farm_hits'] = self.farm_hits
            if self.farm_hook:
                result['farm_hook'] = self.farm_hook
        if self.legs:
            arrived = [leg for leg in self.legs if leg['arrived']]
            result.update(
                travel_legs=len(self.legs), travel_arrived=len(arrived),
                travel_ticks=sum(leg['ticks'] for leg in self.legs), travel_teleports=sum(leg['teleports'] for leg in self.legs),
                travel_falls=sum(leg['falls'] for leg in self.legs), travel_leg_list=self.legs,
            )
        if self.mob_spawns or self.mob_deaths or self.mob_spots:
            deaths = sum(self.mob_deaths.values())
            result.update(
                mob_spawns=sum(self.mob_spawns.values()), mob_deaths=deaths, mob_player_kills=self.mob_player_kills,
                mob_spawns_by_kind=dict(self.mob_spawns), mob_deaths_by_kind=dict(self.mob_deaths),
                mob_life_ticks_mean={kind: statistics.fmean(values) for kind, values in self.mob_death_ticks.items()},
                mob_hits_mean={kind: statistics.fmean(values) for kind, values in self.mob_death_hits.items()},
                mob_suppressed=self.mob_suppressed, **{'mob_' + key: value for key, value in self.mob_counters.items()},
            )
            if self.mob_spots:
                result['mob_spots'] = self.mob_spots[0]
        if self.run_lines:
            result['run_lines'] = list(self.run_lines)
        if self.perf:
            result.update(self.perf)
        return result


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
    hub = HubLog()
    with open(path, encoding='utf-8', errors='replace') as handle:
        for line in handle:
            hub.feed(line)
            if hub.mode in ('spotfarm', 'travel') and 'PLAN#' in line and not HLDBG.search(line):
                # The hub scenarios' travel layer may log its plans under its own tag; count them like the bot's.
                any_plan = ANY_PLAN.search(line)
                if any_plan:
                    line = '[HLDBG t=0] ' + any_plan.group(1)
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
    result.update(hub.result())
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


FARM_ROWS = [
    ('farm kills', 'farm_kills'), ('kills/h', 'farm_kills_per_hour'), ('bot s', 'farm_bot_s'), ('first kill s', 'farm_first_kill_s'),
    ('targets', 'farm_targets'), ('kill ms p50', 'farm_kill_ms_p50'), ('hits/kill', 'farm_kill_hits_mean'),
    ('gap ms p50', 'farm_gap_ms_p50'), ('gap s p50 (clock)', 'farm_gap_s_p50'), ('cleave kills', 'farm_cleave_kills'),
]
WALK_ROWS = [
    ('moving ticks', 'walk_moving'), ('fwd released', 'walk_released'), ('released %', 'walk_released_share'), ('brakes', 'walk_brakes'),
    ('off path', 'walk_off_path'), ('unplanned drops', 'walk_drops'), ('falls', 'walk_falls'),
]
PERF_ROWS = [
    ('tick ms p50', 'tick_ms_p50'), ('tick ms p99', 'tick_ms_p99'), ('tick ms max', 'tick_ms_max'), ('ticks >50ms', 'ticks_over_50ms'),
    ('frame ms p50', 'frame_ms_p50'), ('frame ms p99', 'frame_ms_p99'),
]
TRAVEL_ROWS = [
    ('legs', 'travel_legs'), ('arrived', 'travel_arrived'), ('leg ticks', 'travel_ticks'), ('teleports', 'travel_teleports'),
    ('falls', 'travel_falls'),
]
MOB_ROWS = [
    ('spawns', 'mob_spawns'), ('deaths', 'mob_deaths'), ('player kills', 'mob_player_kills'), ('vanished', 'mob_vanished'),
    ('put back', 'mob_put_back'), ('suppressed', 'mob_suppressed'),
]


def counts(mapping):
    return ', '.join('%s=%s' % (key, number(value)) for key, value in sorted(mapping.items(), key=lambda kv: (-kv[1], kv[0]))) or '-'


def print_perf(result):
    """The PERF line next to the planner's own times (PLAN# lines), when the run logged one."""
    if 'perf_ticks' not in result:
        return
    print('   perf: %s  (%d ticks, %d frames)  plan ms p50=%s p95=%s max=%s' % (
        '  '.join('%s=%s' % (label, number(result.get(key, float('nan')))) for label, key in PERF_ROWS),
        result['perf_ticks'], result['perf_frames'], number(result.get('plan_ms_p50', float('nan'))),
        number(result.get('plan_ms_p95', float('nan'))), number(result.get('plan_ms_max', float('nan')))))


def print_walk(result):
    """The walk's smoothness and safety (AutoTestWalk's WALK line, the executor's off-path and drop events)."""
    if 'walk_moving' not in result and not result.get('walk_off_path') and not result.get('walk_drops'):
        return
    print('   walk: ' + '  '.join('%s=%s' % (label, number(result.get(key, float('nan')))) for label, key in WALK_ROWS))


def print_hub(result):
    if 'farm_kills' in result:
        print('   spot farming (%s): %s' % (result.get('farm_hook', 'from [SpotFarm] lines'),
                                           '  '.join('%s=%s' % (label, number(result.get(key, float('nan')))) for label, key in FARM_ROWS)))
        print('   kills by mob: %s' % counts(result['farm_kills_by_mob']))
        if 'farm_planner' in result:
            print('   planner: %s' % ', '.join('%s=%d' % item for item in result['farm_planner'].items()))
        if 'farm_hits' in result:
            print('   hits: %s' % ', '.join('%s=%d' % item for item in result['farm_hits'].items()))
        print('   stops: %s' % counts(result['farm_stops']))
        print('   states entered: %s' % counts(result['farm_states']))
        if result['farm_state_s']:
            print('   seconds per state: %s' % counts(result['farm_state_s']))
    if 'travel_legs' in result:
        print('   travel: ' + '  '.join('%s=%s' % (label, number(result.get(key, float('nan')))) for label, key in TRAVEL_ROWS))
        for leg in result['travel_leg_list']:
            outcome = 'ARRIVED' if leg['arrived'] else 'FAILED %s' % leg['reason']
            mode = ('tp ' + leg['mode']) if leg['mode'] else ''
            print('     %2d/%d %-15s -> %-15s %-6s %-40s %5d t %3d tp %2d falls  %4d moving %4d released %3d brakes %3d off %2d drops' % (
                leg['leg'], leg['of'], leg['from'], leg['to'], mode, outcome, leg['ticks'], leg['teleports'], leg['falls'],
                leg['moving'], leg['released'], leg['brakes'], leg['off_path'], leg['drops']))
        pairs = {}
        for leg in result['travel_leg_list']:
            if leg['arrived'] and leg['mode']:
                pairs.setdefault((leg['from'], leg['to']), {})[leg['mode']] = leg['ticks']
        for (start, end), ticks in pairs.items():
            if 'on' in ticks and 'off' in ticks and ticks['off'] > 0:
                saved = ticks['off'] - ticks['on']
                print('     shortcut %s -> %s: %d t with teleports vs %d t walking, %d t (%d%%) saved' % (
                    start, end, ticks['on'], ticks['off'], saved, saved * 100 // ticks['off']))
    if 'mob_spawns' in result:
        spots = (' (%d spots)' % result['mob_spots']) if 'mob_spots' in result else ''
        print('   ghouls%s: %s' % (spots, '  '.join('%s=%s' % (label, number(result.get(key, float('nan')))) for label, key in MOB_ROWS)))
        print('   spawns by kind: %s; deaths by kind: %s' % (counts(result['mob_spawns_by_kind']), counts(result['mob_deaths_by_kind'])))
        if result['mob_life_ticks_mean']:
            print('   mean life ticks: %s; mean hits: %s' % (counts(result['mob_life_ticks_mean']), counts(result['mob_hits_mean'])))
    for line in result.get('run_lines', []):
        print('   RUN %s' % line)


def hideonleaf_report(result):
    """Hub scenario logs skip the Hideonleaf rows (all n/a there); every other log reports exactly as before."""
    return result.get('mode') not in ('spotfarm', 'travel')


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
        if hideonleaf_report(result):
            print('   ' + '  '.join('%s=%s' % (label, number(result.get(key, float('nan')))) for label, key in ROWS))
            print('   plan ends: %s' % ', '.join('%s=%d' % item for item in sorted(result['plan_ends'].items(), key=lambda kv: -kv[1])))
        print_perf(result)
        print_walk(result)
        print_hub(result)
    if len(results) > 1:
        print('== mean +- sd over %d runs' % len(results))
        hub_rows = [(label, key) for label, key in PERF_ROWS + WALK_ROWS + FARM_ROWS + TRAVEL_ROWS + MOB_ROWS if any(key in r for r in results)]
        rows = (ROWS if any(hideonleaf_report(r) for r in results) else []) + hub_rows
        for label, key in rows:
            values = [r.get(key) for r in results if isinstance(r.get(key), (int, float)) and not math.isnan(r.get(key))]
            if not values:
                continue
            sd = statistics.stdev(values) if len(values) > 1 else 0.0
            print('   %-16s %10s +- %s' % (label, number(statistics.fmean(values)), number(sd)))
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
