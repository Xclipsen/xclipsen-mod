#!/usr/bin/env python3
"""Rates how someone moves: the owner's own recordings (`/xclipsen dev path record`) and, where the lines match, bot runs.

    python3 -I scripts/path-report.py latest.log                          # every recording and bot run, one column each
    python3 -I scripts/path-report.py upload.log --name hub_corners --list  # one of them, with its warps, drops and corners
    python3 -I scripts/path-report.py hand.log --compare build/sim-autotest/walk/client.log   # hand against bot

A log is latest.log, a mining debug upload or the sim's client.log. Recordings are the `[PTDBG t=..]` lines, bot runs the
`[AMDBG t=..]` replay lines (docs/testing.md, "Path recording" and "Replay lines"); of a bot run only the ticks it walked
count. --compare takes one of each log: the longest, or the one --name / --compare-name picks (part of the name, or its
number in the log). A `-` means the log cannot tell. Run with `python3 -I`: logs are untrusted input.
"""
import argparse
import bisect
import importlib.util
import math
import os
import re
import sys
from collections import Counter

sys.dont_write_bytecode = True
_spec = importlib.util.spec_from_file_location('miner_replay', os.path.join(os.path.dirname(os.path.abspath(__file__)), 'miner-replay.py'))
replay = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(replay)
percentile, median, wrap, angle = replay.percentile, replay.median, replay.wrap, replay.angle

TICKS_PER_SECOND = 20
STILL = 0.03            # blocks per tick: standing
STOP_TICKS = 5          # standing this long is a stop
CAMERA_REST = 0.05      # degrees per tick: the camera rests
TOP_SPEED_TICKS = 10    # the top speed is held this long
DROP_BLOCKS = 1.5       # a fall this deep is a drop, less is a step down
DAMAGE_TICKS = 20       # damage this long after a landing belongs to the drop
ON_TARGET = 1.0         # a warp this close to its predicted landing hit it
CHAIN_TICKS = 25        # clicks at most this long after a landing are a chain
WARP_TICKS = 30         # a bot's click and its teleport at most this far apart
MIN_BOT_TICKS = 40      # shorter bot walks are left out
MIN_FRAME_MS = 4.0      # samples closer together say nothing about the speed
COLUMNS = 4             # columns per table
EYE, SNEAK_EYE = 1.62, 1.27

# Corners: the way in is the piece from 6 to 3 blocks before a point, the way out the one from 3 to 6 blocks behind it.
CORNER_STEP, CORNER_NEAR, CORNER_FAR = 0.25, 3.0, 6.0
CORNER_DEGREES, CORNER_MAX = 35.0, 135.0
TURN_BEGUN = 0.15       # share of the corner the camera has turned when its turn counts as begun


# ── Log ──────────────────────────────────────────────────────────────

NUMBER = r'(-?[\d.]+)'
XYZ = rf'{NUMBER},{NUMBER},{NUMBER}'
PTDBG = re.compile(r'\[PTDBG t=(\d+)\] (.*)')
RECORD = re.compile(r"RECORD v(\d+) name=(\S+) mod=(\S+) island=(\S+)(?: area='(.*)')?")
RECORD_END = re.compile(r"RECORD end why='(.*?)' .*tps=(\S+)")
MOVE = re.compile(rf'MOVE p={XYZ} v={XYZ} g=([01]) s=([01]) r=([01])( u=1)? k=(\S+) f=(\S*)')
ATTR = re.compile(r'ATTR speed=(\d+) step=([\d.]+)')
WARP = re.compile(rf'WARP #(\d+) (ether|instant) from={XYZ} look={NUMBER}/{NUMBER} sneak=(\d+) to=(?:-|{XYZ}) d=(\S+) open=(\d+)')
WARP_CHAT = re.compile(r'WARPCHAT #(\d+) after=\d+ refused=([01]) (.*)')
WARP_NONE = re.compile(r'WARPNONE #(\d+) ')
SERVER_POS = re.compile(rf'SERVERPOS d={NUMBER} from={XYZ} to={XYZ} click=(\S+) warp=(?:-|#(\d+)) off=(\S+)')
HURT = re.compile(rf'HURT hp={NUMBER}>{NUMBER} bar=(\S+) drop=(\S+) landed=(\S+)')


class Tick:
    """One client tick: the body at its end, and what led there since the tick before."""
    __slots__ = ('t', 'x', 'y', 'z', 'ground', 'sneak', 'keys', 'yaw', 'pitch', 'looks', 'speed', 'linked', 'foot', 'jump', 'turn')

    def __init__(self, t, x, y, z, ground, sneak, keys, looks, speed=None):
        self.t, self.x, self.y, self.z, self.ground, self.sneak, self.keys = t, x, y, z, ground, sneak, keys
        self.looks = looks                      # camera samples since the tick before: (ms, yaw, pitch), the tick last
        self.yaw, self.pitch = looks[-1][1:] if looks else (0.0, 0.0)
        self.speed = speed                      # the Speed stat
        self.linked = False                     # follows the tick before it without a gap
        self.foot = (0.0, 0.0, 0.0)             # moved on foot since then
        self.jump = 0.0                         # blocks moved by a teleport since then
        self.turn = 0.0                         # degrees the camera turned since then

    @property
    def flat(self):
        return math.hypot(self.foot[0], self.foot[2])


class Warp:
    def __init__(self, number, click, kind):
        self.number, self.click, self.kind = number, click, kind
        self.sneak = self.planned = self.delay = self.distance = self.off = self.landed = None
        self.open = 0                           # earlier clicks still without an answer
        self.outcome, self.chat = 'open', ''


class Walk:
    def __init__(self, name, kind, about=''):
        self.name, self.kind, self.about = name, kind, about  # kind: 'hand' or 'bot'
        self.ticks, self.warps, self.hurts = [], [], []
        self.lag_backs = [] if kind == 'hand' else None       # (tick, distance, x, y, z)
        self.teleports = []                                   # (tick, distance) without a warp click
        self.end = self.tps = ''


def looks_of(text):
    found = []
    for part in text.split(','):
        ms, _, look = part.partition(':')
        yaw, _, pitch = look.partition('/')
        try:
            found.append((float(ms), float(yaw), float(pitch)))
        except ValueError:
            continue
    return found


def link(before, tick, moved_from=None, jump=0.0):
    """Fills in what `tick` did since `before`; `moved_from`: where a teleport between the two put the player."""
    tick.linked = True
    x, y, z = moved_from or (before.x, before.y, before.z)
    tick.foot, tick.jump = (tick.x - x, tick.y - y, tick.z - z), jump
    yaw, pitch = before.yaw, before.pitch
    for _, next_yaw, next_pitch in tick.looks:
        tick.turn += angle(yaw, pitch, next_yaw, next_pitch)
        yaw, pitch = next_yaw, next_pitch


def recordings(path):
    """The hand recordings of a log and its STATUS and SNEAK lines."""
    walks, status, walk = [], [], None
    seen, moved_to, jump, speed, last = set(), None, 0.0, None, None
    with open(path, encoding='utf-8', errors='replace') as handle:
        for line in handle:
            match = PTDBG.search(line)
            if match is None:
                continue
            t, text = int(match[1]), match[2].rstrip()
            # A retried upload repeats its lines, maybe across two recordings.
            if (t, text) in seen:
                continue
            seen.add((t, text))
            if m := RECORD.match(text):
                walk = Walk(m[2], 'hand', f'{m[5] or m[4]}, mod {m[3]}')
                walks.append(walk)
                moved_to, jump, speed, last = None, 0.0, None, None
                continue
            if text.startswith(('STATUS ', 'SNEAK ')):
                status.append((t, text))
                continue
            if walk is None:
                continue
            if m := MOVE.match(text):
                x, y, z = float(m[1]), float(m[2]), float(m[3])
                if last is not None and t <= last.t:
                    continue
                tick = Tick(t, x, y, z, m[7] == '1', m[8] == '1', '' if m[11] == '-' else m[11], looks_of(m[12]), speed)
                if last is not None and t == last.t + 1:
                    link(last, tick, moved_to, jump)
                moved_to, jump, last = None, 0.0, tick
                if m[10]:
                    last = None     # A menu or the chat is open: not walking, and nothing is measured across it.
                else:
                    walk.ticks.append(tick)
            elif m := ATTR.match(text):
                speed = int(m[1])
            elif m := WARP.match(text):
                warp = Warp(int(m[1]), t, m[2])
                warp.sneak, warp.open = int(m[8]), int(m[13])
                warp.planned = None if m[12] == '-' else float(m[12])
                walk.warps.append(warp)
            elif m := SERVER_POS.match(text):
                distance, to = float(m[1]), (float(m[5]), float(m[6]), float(m[7]))
                moved_to = to
                warp = next((warp for warp in walk.warps if m[9] and warp.number == int(m[9])), None)
                if warp is not None:
                    warp.outcome, warp.delay, warp.distance, warp.landed = 'landed', int(m[8]), distance, t + 1
                    warp.off = None if m[10] == '-' else float(m[10])
                    jump += distance
                elif distance < 2.0:
                    walk.lag_backs.append((t, distance, *to))
                else:
                    walk.teleports.append((t, distance))
                    jump += distance
            elif m := WARP_CHAT.match(text):
                for warp in walk.warps:
                    if warp.number == int(m[1]):
                        warp.chat = m[3]
                        if m[2] == '1':
                            warp.outcome = 'refused'
            elif m := WARP_NONE.match(text):
                for warp in walk.warps:
                    if warp.number == int(m[1]) and warp.outcome == 'open':
                        warp.outcome = 'silent'
            elif m := HURT.match(text):
                walk.hurts.append((t, float(m[1]) - float(m[2]), float(m[1]), m[3], m[4] != '-'))
            elif m := RECORD_END.match(text):
                walk.end, walk.tps = m[1], m[2]
                walk = None
    return walks, status


def bot_runs(path):
    """The walked parts of the miner runs of a log."""
    walks = []
    for number, run in enumerate(replay.parse(path), 1):
        walk = Walk(f'{run.module or "bot"} {number}', 'bot', f'mod {run.mod}' if run.mod else '')
        samples, at, last = run.samples, 0, None
        for index, (t, state, x, y, z, ground, sneak, keys) in enumerate(run.cam):
            looks = []
            while at < len(samples) and samples[at][0] <= t + 1e-6:
                looks.append((samples[at][0] * 1000 / TICKS_PER_SECOND, samples[at][1], samples[at][2]))
                at += 1
            text = ''.join(key for key, bit in replay.KEY_BITS.items() if keys & bit)
            feet = y - (SNEAK_EYE if sneak else EYE)
            if last is not None and any(entry[6] != sneak for entry in run.cam[index - 1:index + 2]):
                # The eye drops a tick before the line says so: take the height that fits the tick before.
                feet = min(y - SNEAK_EYE, y - EYE, key=lambda height: abs(height - last.y))
            tick = Tick(t, x, feet, z, ground, sneak, text, looks)
            after = last is not None and t == last.t + 1
            moved = (tick.x - last.x, tick.y - last.y, tick.z - last.z) if after else (0.0, 0.0, 0.0)
            # A warp onto the goal ends the walk in the tick it lands.
            if not looks or state != 'WALKING' and not is_teleport(*moved):
                last = None
                continue
            if after:
                if is_teleport(*moved):
                    link(last, tick, (tick.x, tick.y, tick.z), math.hypot(*moved))
                else:
                    link(last, tick)
            walk.ticks.append(tick)
            last = tick
        if len(walk.ticks) < MIN_BOT_TICKS:
            continue
        add_bot_warps(walk, run)
        walks.append(walk)
    return walks


def is_teleport(dx, dy, dz):
    """No body moves this far in a tick: Speed 500 runs 1.4 blocks, a jump rises 0.8 with Jump Boost IV, a fall ends at 3.9."""
    return math.hypot(dx, dz) > 2.0 or dy > 1.6 or dy < -4.0


def add_bot_warps(walk, run):
    jumps = [tick for tick in walk.ticks if tick.jump]
    cell, clicks = None, []
    for t, kind, data in run.events:
        if kind == 'warp' and data['what'] == 'start':
            cell = data['cell']
        elif kind == 'click':
            clicks.append((t, data['kind'], cell))
        elif kind == 'click_dropped':
            clicks = [click for click in clicks if click[0] != data['click']]  # Never sent.
    for number, (t, kind, cell) in enumerate(clicks, 1):
        warp = Warp(number, t + 1, kind)  # The trace names the tick before: the click goes out with the next one.
        until = min(t + WARP_TICKS, clicks[number][0] if number < len(clicks) else math.inf)
        landing = next((tick for tick in jumps if t < tick.t <= until), None)
        if landing is None:
            warp.outcome = 'silent'
        else:
            jumps.remove(landing)
            warp.outcome, warp.delay, warp.distance, warp.landed = 'landed', landing.t - warp.click, landing.jump, landing.t
            if cell:
                warp.off = math.dist((landing.x, landing.y, landing.z), (cell[0] + 0.5, cell[1], cell[2] + 0.5))
        walk.warps.append(warp)
    walk.teleports = [(tick.t, tick.jump) for tick in jumps]


def trim(walk):
    """A hand recording without the standing at both ends (typing the command)."""
    moving = [index for index, tick in enumerate(walk.ticks) if tick.flat >= STILL or tick.jump]
    if walk.kind == 'hand':
        walk.ticks = walk.ticks[max(0, moving[0] - 1):moving[-1] + 1] if moving else []
        if moving and moving[0] > 0:
            walk.ticks[0].linked = False  # What it did belongs to the part cut off.
    return walk


# ── Numbers ──────────────────────────────────────────────────────────

def stretches(ticks, good):
    """Runs of linked ticks for which `good` holds: lists of indexes."""
    found, current = [], []
    for index, tick in enumerate(ticks):
        if good(tick) and (not current or tick.linked):
            current.append(index)
            continue
        if current:
            found.append(current)
        current = [index] if good(tick) else []
    if current:
        found.append(current)
    return found


def top_speed(ticks):
    """Fastest half second on foot, blocks per second."""
    best = 0.0
    for part in stretches(ticks, lambda tick: tick.linked and not tick.jump):
        steps = [ticks[index].flat for index in part]
        for end in range(TOP_SPEED_TICKS, len(steps) + 1):
            best = max(best, sum(steps[end - TOP_SPEED_TICKS:end]) / TOP_SPEED_TICKS)
    return best * TICKS_PER_SECOND


def drops_of(walk):
    """Falls deeper than DROP_BLOCKS: from the last tick on the ground to the landing, without a teleport on the way."""
    ticks, drops, edge = walk.ticks, [], None
    for index, tick in enumerate(ticks):
        if not tick.linked or tick.jump:
            edge = None
        if not tick.ground:
            continue
        if edge is not None and index - edge > 1:
            start = ticks[edge]
            height = start.y - tick.y
            if height >= DROP_BLOCKS:
                hurt = next((hurt for hurt in walk.hurts if hurt[4] and 0 <= hurt[0] - tick.t <= DAMAGE_TICKS), None)
                drops.append({
                    'tick': start.t, 'height': height, 'drift': math.hypot(tick.x - start.x, tick.z - start.z), 'air': tick.t - start.t,
                    'damage': None if walk.kind == 'bot' else 0.0 if hurt is None else 100 * hurt[1] / max(hurt[2], 0.01),
                })
        edge = index
    return drops


def heading(dx, dz):
    return math.degrees(math.atan2(-dx, dz))


def corners_of(walk):
    """Changes of the walking direction: how tight they are cut and when the camera turned into them."""
    ticks, corners = walk.ticks, []
    for part in stretches(ticks, lambda tick: not tick.jump and (tick.flat >= STILL or not tick.linked)):
        arc = [0.0]
        for index in part[1:]:
            arc.append(arc[-1] + ticks[index].flat)
        if arc[-1] < 2 * CORNER_FAR:
            continue

        def point(at):
            at = min(max(at, 0.0), arc[-1])
            right = min(max(bisect.bisect_left(arc, at), 1), len(arc) - 1)
            a, b, span = ticks[part[right - 1]], ticks[part[right]], arc[right] - arc[right - 1]
            share = (at - arc[right - 1]) / span if span > 0 else 0.0
            return a.x + (b.x - a.x) * share, a.z + (b.z - a.z) * share

        found = []  # (place, turn, way in, its end, start of the way out, way out), a corner shows over several places
        for step in range(int((arc[-1] - 2 * CORNER_FAR) / CORNER_STEP) + 1):
            at = CORNER_FAR + step * CORNER_STEP
            (ax, az), (bx, bz) = point(at - CORNER_FAR), point(at - CORNER_NEAR)
            (cx, cz), (dx, dz) = point(at + CORNER_NEAR), point(at + CORNER_FAR)
            way_in, way_out = heading(bx - ax, bz - az), heading(dx - cx, dz - cz)
            turn = wrap(way_out - way_in)
            if CORNER_DEGREES <= abs(turn) <= CORNER_MAX:
                found.append((at, turn, way_in, (bx, bz), (cx, cz), way_out))
        while found:
            sharpest = max(abs(entry[1]) for entry in found)
            first = last = next(index for index, entry in enumerate(found) if abs(entry[1]) == sharpest)
            while last + 1 < len(found) and found[last + 1][0] - found[last][0] <= CORNER_STEP and abs(found[last + 1][1]) >= sharpest - 2.0:
                last += 1
            middle = found[(first + last) // 2]
            corners.append(corner(ticks, part, arc, point, *middle))
            found = [entry for entry in found if abs(entry[0] - middle[0]) > CORNER_FAR]
    return sorted(corners, key=lambda entry: entry['tick'])


def corner(ticks, part, arc, point, at, turn, way_in, before, behind, way_out):
    # The corner itself is where the lines of the way in and the way out cross.
    ix, iz = -math.sin(math.radians(way_in)), math.cos(math.radians(way_in))
    ox, oz = -math.sin(math.radians(way_out)), math.cos(math.radians(way_out))
    along = ((behind[0] - before[0]) * oz - (behind[1] - before[1]) * ox) / (ix * oz - iz * ox)
    cross = before[0] + ix * along, before[1] + iz * along
    spots = [at + step * CORNER_STEP for step in range(-int(CORNER_FAR / CORNER_STEP), int(CORNER_FAR / CORNER_STEP) + 1)]
    apex = min(spots, key=lambda spot: math.dist(point(spot), cross))

    first = bisect.bisect_left(arc, at - 2 * CORNER_FAR)
    last = min(bisect.bisect_right(arc, at + CORNER_FAR), len(part) - 1)

    def half(progress):
        """The place (index into arc) from which on the turn is half done."""
        done = None
        for index in range(last, first, -1):
            if progress(index) < 0.5:
                break
            done = index
        return done

    def body(index):
        tick = ticks[part[index]]
        return wrap(heading(tick.foot[0], tick.foot[2]) - way_in) / turn

    def camera(index):
        return wrap(ticks[part[index]].yaw - way_in) / turn

    body_half, camera_half = half(body), half(camera)
    lead = begun = None
    if camera_half is not None:
        if body_half is not None:
            lead = body_half - camera_half
        start = camera_half
        while start > first and camera(start - 1) >= TURN_BEGUN:
            start -= 1
        begun = apex - arc[start]
    return {'tick': ticks[part[min(bisect.bisect_left(arc, at), len(part) - 1)]].t, 'degrees': turn, 'cut': math.dist(point(apex), cross), 'lead': lead, 'begun': begun}


def share(part, whole):
    return 100 * part / whole if whole else None


def frame_speeds(walk):
    """Degrees per second between the camera samples of two frames. The tick's own sample, the last of each line, is left out:
    the mouse turns the camera after the tick, so it still shows the frame before."""
    speeds, clock, last = [], 0.0, None
    for tick in walk.ticks:
        if not tick.linked:
            last = None
        for at, yaw, pitch in tick.looks[:-1]:
            # Hand lines count the milliseconds from the last line, bot lines from the start of the log.
            at += clock
            if last is not None:
                if at - last[0] < MIN_FRAME_MS:
                    continue  # Counts with the next sample.
                if (yaw, pitch) != last[1:]:
                    speeds.append(angle(*last[1:], yaw, pitch) * 1000 / (at - last[0]))
            last = (at, yaw, pitch)
        if walk.kind == 'hand' and tick.looks:
            clock += tick.looks[-1][0]
    return speeds


def measure(walk):
    ticks = walk.ticks
    linked = [tick for tick in ticks if tick.linked]
    moving = [tick for tick in linked if tick.flat >= STILL and not tick.jump]
    foot = sum(math.hypot(*tick.foot) for tick in linked)
    flat = sum(tick.flat for tick in moving)
    warped = sum(tick.jump for tick in linked)
    seconds = len(ticks) / TICKS_PER_SECOND
    turns = [tick.turn for tick in linked if tick.turn >= CAMERA_REST]
    frames = frame_speeds(walk)
    changes = sum(1 for before, tick in zip(ticks, ticks[1:]) if tick.linked and (before.keys, before.sneak) != (tick.keys, tick.sneak))
    combos = Counter(('C' if tick.sneak else '') + tick.keys or 'none' for tick in linked)
    pitches = [tick.pitch for tick in moving if tick.ground]
    jumps = sum(1 for before, tick in zip(ticks, ticks[1:]) if tick.linked and not tick.jump and before.ground and not tick.ground and tick.foot[1] > 0.3)
    stops = [part for part in stretches(ticks, lambda tick: tick.linked and tick.flat < STILL and not tick.jump) if len(part) >= STOP_TICKS]
    drops, corners = drops_of(walk), corners_of(walk)
    numbers = {
        'walk': walk, 'drops': drops, 'corners': corners, 'combos': combos, 'combo_ticks': len(linked),
        'seconds': seconds, 'blocks': foot + warped, 'foot': foot, 'warped': warped, 'foot_share': share(foot, foot + warped),
        'speed': (foot + warped) / seconds if seconds else None, 'foot_speed': flat * TICKS_PER_SECOND / len(moving) if moving else None,
        'top_speed': top_speed(ticks), 'stat': median([tick.speed for tick in ticks if tick.speed is not None]),
        'key_changes': changes * TICKS_PER_SECOND / len(linked) if linked else None,
        'turn_p50': percentile(turns, 0.5), 'turn_p90': percentile(turns, 0.9), 'turn_p99': percentile(turns, 0.99), 'turn_max': max(turns, default=None),
        'frame_p50': percentile(frames, 0.5), 'frame_p90': percentile(frames, 0.9), 'frame_p99': percentile(frames, 0.99),
        'rest': share(sum(1 for tick in moving if tick.turn < CAMERA_REST), len(moving)),
        'per_block': sum(tick.turn for tick in moving) / flat if flat else None,
        'pitch': median(pitches), 'pitch_low': percentile(pitches, 0.1), 'pitch_high': percentile(pitches, 0.9),
        'jumps': jumps, 'stops': len(stops), 'stop_share': share(sum(map(len, stops)), len(ticks)),
        'stop_max': max(map(len, stops), default=0) / TICKS_PER_SECOND,
        'drop_count': len(drops), 'drop_max': max((drop['height'] for drop in drops), default=None),
        'drift': median([drop['drift'] for drop in drops]),
        'hurt_drops': None if walk.kind == 'bot' else sum(1 for drop in drops if drop['damage']),
        'lag_backs': None if walk.lag_backs is None else len(walk.lag_backs), 'teleports': len(walk.teleports),
        'corner_count': len(corners), 'cut': median([corner['cut'] for corner in corners]),
        'lead': median([corner['lead'] for corner in corners if corner['lead'] is not None]),
        'begun': median([corner['begun'] for corner in corners if corner['begun'] is not None]),
    }
    numbers.update(warp_numbers(walk))
    return numbers


def warp_numbers(walk):
    warps = walk.warps
    landed = [warp for warp in warps if warp.outcome == 'landed']
    # A click before the last answer was aimed from a place the player had left by then.
    aimed = [warp for warp in landed if warp.off is not None and not warp.open]
    by_tick = {tick.t: index for index, tick in enumerate(walk.ticks)}
    still, running = [], 0
    for warp in warps:
        index = by_tick.get(warp.click - 1)
        if index is None:
            continue
        ticks = 0
        while index >= 0 and walk.ticks[index].linked and walk.ticks[index].flat < STILL and not walk.ticks[index].jump:
            ticks, index = ticks + 1, index - 1
        still.append(ticks)
        running += ticks == 0
    chained = [after.click - before.landed for before, after in zip(warps, warps[1:])
               if before.landed is not None and 0 <= after.click - before.landed <= CHAIN_TICKS]
    return {
        'warps': len(warps), 'ether': sum(warp.kind == 'ether' for warp in warps), 'landed': share(len(landed), len(warps)),
        'refused': sum(warp.outcome == 'refused' for warp in warps), 'silent': sum(warp.outcome == 'silent' for warp in warps),
        'delay': median([warp.delay for warp in landed]), 'delay_p90': percentile([warp.delay for warp in landed], 0.9),
        'on_target': share(sum(warp.off <= ON_TARGET for warp in aimed), len(aimed)), 'warp_blocks': median([warp.distance for warp in landed]),
        'sneak': median([warp.sneak for warp in warps if warp.kind == 'ether' and warp.sneak is not None]),
        'running': share(running, len(still)), 'still': median(still), 'chain': median(chained),
    }


# ── Output ───────────────────────────────────────────────────────────

# key, label, format; a line without a key is a heading.
ROWS = [
    (None, 'Way', ''),
    ('seconds', 'time, s', '.1f'), ('blocks', 'length, blocks', '.0f'), ('foot_share', 'on foot, %', '.0f'), ('warped', 'by warp, blocks', '.0f'),
    ('stat', 'Speed stat', '.0f'), ('speed', 'average, blocks/s', '.1f'), ('foot_speed', 'on foot while moving, blocks/s', '.1f'),
    ('top_speed', 'top half second on foot, blocks/s', '.1f'),
    ('stops', 'stops', 'd'), ('stop_share', 'standing, % of the time', '.0f'), ('stop_max', 'longest stop, s', '.1f'),
    ('jumps', 'jumps', 'd'), ('lag_backs', 'lag backs', 'd'), ('teleports', 'teleports without a click', 'd'),
    (None, 'Warps', ''),
    ('warps', 'clicks', 'd'), ('ether', 'of them etherwarps', 'd'), ('landed', 'landed, %', '.0f'), ('refused', 'refused with a message', 'd'),
    ('silent', 'no answer', 'd'), ('delay', 'delay, ticks (median)', '.0f'), ('delay_p90', 'delay, ticks (90 %)', '.0f'),
    ('on_target', f'within {ON_TARGET:.0f} block of the aim, %', '.0f'), ('warp_blocks', 'distance, blocks (median)', '.1f'),
    ('sneak', 'sneaked before the click, ticks', '.0f'), ('running', 'clicked while moving, %', '.0f'),
    ('still', 'stood before the click, ticks', '.0f'), ('chain', 'landing to next click, ticks', '.0f'),
    (None, 'Camera', ''),
    ('rest', 'at rest while moving, % of ticks', '.0f'), ('per_block', 'degrees per block', '.1f'),
    ('turn_p50', 'turning, degrees/tick (median)', '.1f'), ('turn_p90', 'turning, degrees/tick (90 %)', '.1f'),
    ('turn_p99', 'turning, degrees/tick (99 %)', '.1f'), ('turn_max', 'turning, degrees/tick (most)', '.1f'),
    ('frame_p50', 'between frames, degrees/s (median)', '.0f'), ('frame_p90', 'between frames, degrees/s (90 %)', '.0f'),
    ('frame_p99', 'between frames, degrees/s (99 %)', '.0f'),
    ('pitch', 'pitch while walking (median)', '.0f'), ('pitch_low', 'pitch while walking (10 %)', '.0f'), ('pitch_high', 'pitch while walking (90 %)', '.0f'),
    (None, 'Corners', ''),
    ('corner_count', f'corners over {CORNER_DEGREES:.0f} degrees', 'd'), ('cut', 'cut, blocks (median)', '.1f'),
    ('begun', 'camera begins, blocks before (median)', '.1f'), ('lead', 'camera ahead of the body, ticks (median)', '.0f'),
    (None, 'Drops', ''),
    ('drop_count', f'drops over {DROP_BLOCKS} blocks', 'd'), ('drop_max', 'deepest, blocks', '.1f'), ('drift', 'drift past the edge, blocks (median)', '.1f'),
    ('hurt_drops', 'with damage', 'd'),
    (None, 'Keys', ''),
    ('key_changes', 'changes per second', '.1f'),
]
COMBO_ROWS = 8


def cell(value, form):
    return '-' if value is None else format(int(value) if form == 'd' else value, form)


def print_table(columns, out=print):
    names = [f'{column["walk"].name} ({column["walk"].kind})' for column in columns]
    width = max(14, *(len(name) + 2 for name in names))
    label = 2 + max(len(row[1]) for row in ROWS)
    out(' ' * label + ''.join(name.rjust(width) for name in names))
    for key, text, form in ROWS:
        out(text if key is None else f'  {text}'.ljust(label) + ''.join(cell(column[key], form).rjust(width) for column in columns))
    combos = Counter()
    for column in columns:
        for combo, count in column['combos'].items():
            combos[combo] += count / max(1, column['combo_ticks'])
    for combo, _ in combos.most_common(COMBO_ROWS):
        shares = [share(column['combos'][combo], column['combo_ticks']) for column in columns]
        out(f'  {combo}, % of ticks'.ljust(label) + ''.join(cell(value, '.0f').rjust(width) for value in shares))
    out('  (F B L R = forward back left right, J = jump, S = sprint, C = sneak)')


def print_list(numbers, out=print):
    walk = numbers['walk']
    out(f'\n{walk.name}: {walk.about or walk.kind}' + (f', ended {walk.end}, TPS {walk.tps}' if walk.end else ''))
    for warp in walk.warps:
        result = f'after {warp.delay}t, {warp.distance:.1f} blocks, {cell(warp.off, ".2f")} off' if warp.outcome == 'landed' else warp.outcome
        out(f'  t={warp.click:<7} warp #{warp.number} {warp.kind:<8} {result}' + (f' ({warp.chat})' if warp.chat else ''))
    for drop in numbers['drops']:
        damage = '' if drop['damage'] is None else f', {drop["damage"]:.0f} % health lost' if drop['damage'] else ', no damage'
        out(f'  t={drop["tick"]:<7} drop {drop["height"]:.1f} blocks in {drop["air"]}t, {drop["drift"]:.1f} past the edge{damage}')
    for corner in numbers['corners']:
        out(f'  t={corner["tick"]:<7} corner {corner["degrees"]:+.0f} degrees, cut {corner["cut"]:.1f} blocks, '
            f'camera begins {cell(corner["begun"], ".1f")} blocks before, {cell(corner["lead"], "d")}t ahead of the body')
    for tick, distance, x, y, z in walk.lag_backs or []:
        out(f'  t={tick:<7} lag back {distance:.2f} blocks to {x:.1f},{y:.1f},{z:.1f}')
    for tick, distance in walk.teleports:
        out(f'  t={tick:<7} teleport without a click, {distance:.1f} blocks')


def load(path, name):
    """The recordings and bot runs of a log that `name` picks (all without one), and its status lines."""
    walks, status = recordings(path)
    walks = [walk for walk in map(trim, walks + bot_runs(path)) if walk.ticks]
    if not walks and not status:
        sys.exit(f'{path}: no path recording and no bot run with replay lines in this log')
    if name:
        picked = [walks[int(name) - 1]] if name.isdecimal() and 1 <= int(name) <= len(walks) else [walk for walk in walks if name in walk.name]
        if not picked:
            sys.exit(f'{path}: no "{name}", there are: {", ".join(f"{index} {walk.name}" for index, walk in enumerate(walks, 1)) or "none"}')
        walks = picked
    return walks, status


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('log')
    parser.add_argument('--compare', metavar='LOG2', help='a second log: the longest of each, side by side')
    parser.add_argument('--name', help='only this recording or run: part of its name, or its number in the log')
    parser.add_argument('--compare-name', help='the same for the log given with --compare')
    parser.add_argument('--list', action='store_true', help='also list every warp, drop, corner and lag back')
    args = parser.parse_args(arguments)

    walks, status = load(args.log, args.name)
    if args.compare:
        others, _ = load(args.compare, args.compare_name)
        if not walks or not others:
            sys.exit('one of the logs has only status lines')
        walks = [max(side, key=lambda walk: len(walk.ticks)) for side in (walks, others)]
    for tick, text in status:
        print(f't={tick} {text}')
    columns = [measure(walk) for walk in walks]
    for index in range(0, len(columns), COLUMNS):
        print()
        print_table(columns[index:index + COLUMNS])
    if args.list:
        for numbers in columns:
            print_list(numbers)


if __name__ == '__main__':
    sys.exit(main())
