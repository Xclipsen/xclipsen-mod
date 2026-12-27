#!/usr/bin/env python3
"""Builds a browser replay of an Auto Miner / Commission Macro run from its log, and rates the run in numbers.

The page (one self-contained HTML file, three.js from a CDN) shows the run through the bot's own camera and from behind,
with the mined blocks changing, a timeline coloured by what the bot did, the run's numbers and its longest gaps. The
numbers are also printed here, for tuning the bot. Texts on the page are German.

    python3 -I scripts/miner-replay.py build/sim-autotest/base-glacite/client.log --terrain data/glacite-region --out replay.html
    python3 -I scripts/miner-replay.py after.log --compare before.log --terrain data/glacite-region --out replay.html
    python3 -I scripts/miner-replay.py client.log --stats-only
    python3 -I scripts/miner-replay.py client.log --stats-only --hand la_trace_30fps.csv

<log> is the sim's client.log or a mining debug upload; with --compare it is the new run ("Nachher") and --compare the
old one ("Vorher"). The player needs the REPLAY/CAM/BLK lines (docs/testing.md, "Replay lines"); without them the page
and --stats-only still give every number that does not need the camera. A log with several runs: the longest one, or --run N.

Terrain comes from Bobby region files (read-only, see scripts/bobby-island-report.py), only the blocks that can be seen
from open space around the path. Run with `python3 -I`: logs and region files are untrusted input.
"""
import argparse
import base64
import bisect
import csv
import importlib.util
import json
import math
import os
import re
import statistics
import struct
import sys
from array import array

HERE = os.path.dirname(os.path.abspath(__file__))
PAGE_DIR = os.path.join(HERE, '..', 'tools', 'miner-replay')
TICKS_PER_SECOND = 20
TICKS_PER_MINUTE = 1200

# What the bot did in a tick; the order is the page's order (legend, bars, colours).
CATEGORIES = ['dig', 'aim', 'ability', 'walk', 'warp', 'wait', 'futile']
CATEGORY_LABELS = {
    'dig': 'Graben', 'aim': 'Drehen und zielen', 'ability': 'Pickobulus', 'walk': 'Laufen', 'warp': 'Warpen',
    'wait': 'Warten', 'futile': 'Umsonst gegraben',
}
CATEGORY_NOTES = {
    'dig': 'Der Block, an dem er gräbt, geht danach auch kaputt.',
    'aim': 'Im Abbau-Modus, aber gerade ohne laufenden Dig.',
    'ability': 'Zielen, werfen und zurückdrehen.',
    'walk': 'Zu Fuß zum nächsten Platz.',
    'warp': 'Etherwarp, Transmission oder /warp, vom Entschluss bis zur Landung.',
    'wait': 'Kein Ziel in Sicht, Wegsuche, Werkzeugwechsel, Commission abholen.',
    'futile': 'Digs, die abgebrochen wurden oder nie fertig wurden.',
}

# Marks for "gut / mittel / schwach" on the page: guide values, not measured limits. (good from, weak from)
RATINGS = {'dig_share': (80.0, 65.0), 'turn_waste': (15.0, 35.0)}

GAP_LIST = 12
DETOUR_LIST = 8
# A turn between two digs counts as a detour when it took this many degrees more than the direct way and this share of it.
DETOUR_MIN_DEGREES = 20.0
DETOUR_MIN_SHARE = 0.35
OVERSHOOT_DEGREES = 1.0
# A failsafe this many ticks after a warp began or landed is put down to the warp.
WARP_STOP_TICKS = 40
# Pickobulus breaks blocks within a few blocks of where it hits.
THROW_BLOCKS = 6.0
# Mining Spread takes blocks next to the dug one and next to those.
SPREAD_BLOCKS = 4.0

# The flow of camera and feet is measured as in a 30 fps video of a player, so both can stand side by side (see Flow).
FLOW_RATE = 30
REST_DEGREES = 3.0      # slower than this (deg/s) the camera stands
REST_SECONDS = 0.1      # a shorter stand is no rest
MOVING_BLOCKS = 0.4     # faster than this (blocks/s, sideways) the body moves
BURST_GAP_SECONDS = 0.15  # movement keys let go for no longer than this are still one burst


# ── Log ──────────────────────────────────────────────────────────────

AMDBG = re.compile(r'\[AMDBG t=(\d+)\] (.*)')
SIM = re.compile(r'\[MiningSim\] (.*)')
CAM = re.compile(r'CAM st=(\w+) e=(-?[\d.]+),(-?[\d.]+),(-?[\d.]+) g=([01]) s=([01]) k=(\S+)(?: f=(\S*))?')
BLK = re.compile(r'BLK (-?\d+),(-?\d+),(-?\d+) (\S+)')
REPLAY = re.compile(r'REPLAY v(\d+) module=(.*?) mod=(\S+) speed=(\S+)')
START = re.compile(r'START (.+?) at \((.+?)\) ')
STOP = re.compile(r"STOP '(.*?)' \((\w+)\) in (\w+)")
STATE = re.compile(r'STATE (\w+) -> (\w+) \((.*)\)')
POS = r'(-?\d+), (-?\d+), (-?\d+)'
XYZ = r'\((-?[\d.]+),(-?[\d.]+),(-?[\d.]+)\)'
TARGET = re.compile(rf'TARGET {POS} (\S+) ticks=(\d+) .*?aim={XYZ}')
DIG = re.compile(rf'DIG started on {POS} ')
BROKEN = re.compile(rf'BROKEN {POS} (\S+) (?:by the dig in (\d+)t \(expected (\d+)\)|before the dig started)')
DROP = re.compile(rf'(?:DROP|EXCLUDE) {POS}(?: for \d+t)?(?: \(again\))?: (.*)')
STALE = re.compile(rf'(?:STALE dig|RESTART click) on {POS}')
GLANCE = re.compile(r'GLANCE (\d+)t ')
HESITATE = re.compile(r'HESITATE (\d+)t ')
OFF = re.compile(rf'OFF {POS} for (\d+)t')
WARP = re.compile(r'WALK (WARP|AOTV) #\d+ (\w+)(?: (.*))?')
WARP_CELL = re.compile(r'(-?\d+),(-?\d+),(-?\d+)')
WARP_CLICK = re.compile(rf'WALKER WARP (TRANSMISSION )?CLICK at {XYZ}')
USE_DROPPED = re.compile(r'USE click of tick (\d+) dropped')
HOP_LANDED = re.compile(r'WALKER HOP landed after (\d+)t at (-?[\d.]+),(-?[\d.]+),(-?[\d.]+)')
CAMP = re.compile(rf'CAMP WARP (sent|arrived)(?:.*?at {XYZ})?')
TRIP = re.compile(r'WALK TRIP #(\d+) (.+?) (-?[\d,-]+)->(-?[\d,-]+) ticks=(-?\d+) walked=(\S+) planned=(\S+)')
ABILITY_AT = re.compile(rf'ABILITY (\S+) at {POS} value=\S+ blocks=(\d+)')
ABILITY_END = re.compile(r'ABILITY (\S+) (done|failed): (.*)')
FAILSAFE = re.compile(r'FAILSAFE (.+?) triggered \((\w+)\): (.*)')
SIM_BREAK = re.compile(rf'BREAK (\S+) (\S+) at {POS}(?:.*? spread=(\d+))?')
SIM_ABILITY = re.compile(r'ABILITY (\S+) #\d+ at .*? broke (\d+)')
SIM_REGEN = re.compile(rf'(?:PICKOBULUS )?REGEN (\S+) at {POS}')

KEY_BITS = {'F': 1, 'B': 2, 'L': 4, 'R': 8, 'J': 16, 'S': 32}
MOVEMENT_KEYS = 1 | 2 | 4 | 8


class Run:
    """One bot run: its trace events and the camera, in client ticks."""

    def __init__(self, tick):
        self.start = tick
        self.stop = None        # tick of the STOP line
        self.end = tick         # last tick seen
        self.module = self.mod = self.speed = ''
        self.stop_reason = self.stop_cause = ''
        self.failsafe = ''
        self.events = []        # (tick, kind, data dict)
        self.cam = []           # (tick, state, x, y, z, ground, sneak, keys)
        self.samples = []       # (tick as float, yaw, pitch)
        self.blocks = []        # (tick, x, y, z, block id)

    @property
    def ticks(self):
        return max(1, self.end - self.start)


def parse(path):
    """Every run of a log, in order."""
    runs, run, tick = [], None, None
    header = None
    earlier_blocks = []
    prev_cam = None
    with open(path, encoding='utf-8', errors='replace') as handle:
        for line in handle:
            match = AMDBG.search(line)
            if match is None:
                if run is not None and run.stop is None and (match := SIM.search(line)):
                    _sim_line(run, tick, match.group(1))
                continue
            tick, text = int(match.group(1)), match.group(2).rstrip()
            if m := REPLAY.match(text):
                header = m
                if run is not None and run.stop is None:
                    run.module, run.mod, run.speed = m[2], m[3], m[4]
                continue
            if m := START.match(text):
                run = Run(tick)
                run.module = m[1]
                if header is not None:
                    run.mod, run.speed = header[3], header[4]
                run.blocks = [(tick, *change[1:]) for change in earlier_blocks]
                runs.append(run)
                prev_cam = None
                continue
            if m := BLK.match(text):
                change = (tick, int(m[1]), int(m[2]), int(m[3]), m[4])
                if run is None or run.stop is not None:
                    earlier_blocks.append(change)
                else:
                    run.blocks.append(change)
                continue
            if run is None or run.stop is not None:
                continue
            run.end = max(run.end, tick)
            if m := CAM.match(text):
                run.cam.append((tick, m[1], float(m[2]), float(m[3]), float(m[4]), m[5] == '1', m[6] == '1',
                                sum(KEY_BITS.get(key, 0) for key in m[7])))
                _samples(run, tick, prev_cam, m[8] or '')
                prev_cam = tick
            else:
                _trace_line(run, tick, text)
    return runs


def _samples(run, tick, prev_tick, text):
    """The camera samples of one CAM line on the tick scale; the last one is the tick itself."""
    found = []
    for part in text.split(','):
        ms, _, look = part.partition(':')
        yaw, _, pitch = look.partition('/')
        try:
            found.append((int(ms), float(yaw), float(pitch)))
        except ValueError:
            continue
    if not found:
        return
    since = prev_tick if prev_tick is not None else tick - 1
    total = max(found[-1][0], 1)
    for ms, yaw, pitch in found:
        at = since + (tick - since) * ms / total
        if run.samples:
            last = run.samples[-1]
            if at <= last[0]:
                at = last[0] + 1e-3
            if at - last[0] > 2.0:
                # Nothing was logged for a while (a stall, a world change): hold the look instead of drifting over the gap.
                run.samples.append((at - 0.5, last[1], last[2]))
        run.samples.append((at, yaw, pitch))


def _sim_line(run, tick, text):
    if tick is None:
        return
    if m := SIM_BREAK.match(text):
        run.events.append((tick, 'sim_break', {'family': m[1], 'pos': (int(m[3]), int(m[4]), int(m[5])), 'spread': int(m[6] or 0)}))
    elif m := SIM_ABILITY.match(text):
        run.events.append((tick, 'sim_ability', {'blocks': int(m[2])}))
    elif m := SIM_REGEN.match(text):
        run.blocks.append((tick, int(m[2]), int(m[3]), int(m[4]), m[1]))


def _trace_line(run, tick, text):
    def add(event, **data):
        run.events.append((tick, event, data))

    def pos(m, first=1):
        return int(m[first]), int(m[first + 1]), int(m[first + 2])

    word = text.split(' ', 1)[0]
    if word == 'STATE' and (m := STATE.match(text)):
        add('state', old=m[1], new=m[2], why=m[3])
    elif word == 'TARGET' and (m := TARGET.match(text)):
        add('target', pos=pos(m), family=m[4], ticks=int(m[5]), aim=(float(m[6]), float(m[7]), float(m[8])))
    elif word == 'DIG' and (m := DIG.match(text)):
        add('dig', pos=pos(m))
    elif word == 'BROKEN' and (m := BROKEN.match(text)):
        add('broken', pos=pos(m), family=m[4], took=int(m[5]) if m[5] else None, expected=int(m[6]) if m[6] else None)
    elif word in ('DROP', 'EXCLUDE') and (m := DROP.match(text)):
        add('drop', pos=pos(m), why=m[4])
    elif word in ('STALE', 'RESTART') and (m := STALE.match(text)):
        add('stale', pos=pos(m))
    elif word == 'GLANCE' and (m := GLANCE.match(text)):
        add('glance', ticks=int(m[1]))
    elif word == 'HESITATE' and (m := HESITATE.match(text)):
        add('hesitate', ticks=int(m[1]))
    elif word == 'OFF' and (m := OFF.match(text)):
        add('off', pos=pos(m), ticks=int(m[4]))
    elif word == 'WALK' and (m := WARP.match(text)):
        cell = WARP_CELL.search(m[3] or '') if m[2] == 'start' else None
        add('warp', kind=m[1], what=m[2], cell=pos(cell) if cell else None, detail=m[3] or '')
    elif word == 'WALK' and (m := TRIP.match(text)):
        add('trip', outcome=m[2], ticks=int(m[5]), walked=float(m[6]), planned=float(m[7]))
    elif word == 'WALKER' and (m := WARP_CLICK.match(text)):
        add('click', kind='instant' if m[1] else 'ether')
    elif word == 'USE' and (m := USE_DROPPED.match(text)):
        add('click_dropped', click=int(m[1]))
    elif word == 'WALKER' and (m := HOP_LANDED.match(text)):
        add('landed', feet=(float(m[2]), float(m[3]), float(m[4])))
    elif word == 'CAMP' and (m := CAMP.match(text)):
        add('camp', what=m[1], feet=(float(m[2]), float(m[3]), float(m[4])) if m[2] else None)
    elif word == 'ABILITY' and (m := ABILITY_AT.match(text)):
        add('ability', name=m[1], pos=pos(m, 2), blocks=int(m[5]))
    elif word == 'ABILITY' and (m := ABILITY_END.match(text)):
        add('ability_end', name=m[1], ok=m[2] == 'done', why=m[3])
    elif word == 'FAILSAFE' and (m := FAILSAFE.match(text)):
        run.failsafe = m[3]
        add('failsafe', guard=m[1], action=m[2], why=m[3])
    elif word == 'STOP' and (m := STOP.match(text)):
        run.stop, run.stop_reason, run.stop_cause = tick, m[1], m[2]
        run.end = tick


# ── What the bot did, tick by tick ──────────────────────────────────

class Dig:
    __slots__ = ('start', 'end', 'pos', 'outcome', 'family', 'expected', 'why')

    def __init__(self, start, pos):
        self.start, self.pos = start, pos
        self.end, self.outcome, self.family, self.expected, self.why = None, 'open', '', None, ''


class Warp:
    __slots__ = ('start', 'end', 'kind', 'cell', 'feet', 'outcome', 'detail', 'ground')

    def __init__(self, start, kind, cell):
        self.start, self.kind, self.cell = start, kind, cell
        self.end, self.feet, self.outcome, self.detail, self.ground = None, None, 'open', '', ''


class Story:
    """The run as digs, warps, states and a category for every tick."""

    def __init__(self, run):
        self.run = run
        self.digs, self.warps, self.states = [], [], []  # states: (tick, state, why)
        self._collect()
        self.category = self._categories()  # one entry per tick from run.start
        self.deg = self._turning()          # degrees turned up to the end of tick index i
        self.gaps = self._gaps()
        self.turns = self._turns()

    def _collect(self):
        run, dig, warp = self.run, None, None
        first = next((data['old'] for _, kind, data in run.events if kind == 'state'), None)
        self.states.append((run.start, first or (run.cam[0][1] if run.cam else 'MINING'), ''))

        def close(tick, outcome, why='', **more):
            nonlocal dig
            if dig is not None:
                dig.end, dig.outcome, dig.why = tick, outcome, why
                for name, value in more.items():
                    setattr(dig, name, value)
                dig = None

        def end_warp(tick, outcome, detail=''):
            nonlocal warp
            if warp is not None:
                warp.end, warp.outcome, warp.detail = tick, outcome, detail
                warp = None

        family = ''
        for tick, kind, data in run.events:
            if kind == 'state':
                self.states.append((tick, data['new'], data['why']))
                if data['new'] != 'MINING':
                    close(tick, 'aborted', data['why'])
            elif kind == 'target':
                family = data['family']
                if dig is not None and dig.pos != data['pos']:
                    close(tick, 'aborted', 'anderes Ziel')
            elif kind == 'dig':
                close(tick, 'aborted', 'neu angesetzt')
                dig = Dig(tick, data['pos'])
                dig.family = family
                self.digs.append(dig)
            elif kind == 'broken':
                if data['took'] is not None:
                    if dig is None or dig.pos != data['pos']:
                        # The bot counts a dig on across a stale click; there is no second "DIG started" line for it.
                        close(tick, 'aborted', 'anderes Ziel')
                        dig = self._resumed(data['pos'], tick - data['took'])
                    close(tick, 'broken', family=data['family'], expected=data['expected'])
                else:
                    close(tick, 'aborted', 'schon weg')
            elif kind == 'drop':
                close(tick, 'given_up' if 'not broken after' in data['why'] else 'aborted', data['why'])
            elif kind == 'stale':
                close(tick, 'aborted', 'neu angesetzt')
            elif kind == 'warp':
                if data['what'] == 'start':
                    end_warp(tick, 'failed')
                    warp = Warp(tick, 'etherwarp' if data['kind'] == 'WARP' else 'transmission', data['cell'])
                    self.warps.append(warp)
                elif warp is not None:
                    end_warp(tick, data['what'], '' if data['what'] == 'landed' else data['detail'])
            elif kind == 'landed' and warp is not None:
                warp.feet = data['feet']
            elif kind == 'camp':
                if data['what'] == 'sent' and (warp is None or warp.kind != 'camp'):
                    end_warp(tick, 'failed')
                    warp = Warp(tick, 'camp', None)
                    self.warps.append(warp)
                elif data['what'] == 'arrived' and warp is not None and warp.kind == 'camp':
                    warp.feet = data['feet']
                    end_warp(tick, 'landed')
        close(run.end, 'aborted', 'Lauf zu Ende')
        end_warp(run.end, 'open')
        if run.stop_cause == 'failsafe' and self.warps:
            last = self.warps[-1]
            if run.end - (last.end if last.end is not None else last.start) <= WARP_STOP_TICKS:
                last.outcome, last.detail = 'stopped', run.stop_reason

    def _resumed(self, pos, start):
        """The dig on `pos` the bot had started at `start`, which a stale click had closed; else a new one from there."""
        for dig in reversed(self.digs):
            if dig.pos == pos and abs(dig.start - start) <= 1:
                return dig
            if dig.start < start - 1:
                break
        dig = Dig(max(start, self.run.start), pos)
        self.digs.append(dig)
        return dig

    def _categories(self):
        run = self.run
        by_state = {'WALKING': 'walk', 'ABILITY': 'ability', 'TRAVEL': 'warp', 'MINING': 'aim'}
        category = ['wait'] * run.ticks

        def paint(start, end, name, only=None):
            for index in range(max(0, start - run.start), min(run.ticks, end - run.start)):
                if only is None or category[index] == only:
                    category[index] = name

        for index, (tick, state, _) in enumerate(self.states):
            until = self.states[index + 1][0] if index + 1 < len(self.states) else run.end
            paint(tick, until, by_state.get(state, 'wait'))
        for warp in self.warps:
            paint(warp.start, warp.end, 'warp')
        for dig in self.digs:
            paint(dig.start, dig.end, 'dig' if dig.outcome == 'broken' else 'futile', only='aim')
        return category

    def _turning(self):
        """Degrees the camera turned from the start up to the end of each tick, or None without camera lines."""
        run = self.run
        if len(run.samples) < 2:
            return None
        deg = [0.0] * (run.ticks + 1)
        for (_, yaw0, pitch0), (at, yaw1, pitch1) in zip(run.samples, run.samples[1:]):
            index = min(run.ticks, max(0, math.ceil(at) - run.start))
            deg[index] += angle(yaw0, pitch0, yaw1, pitch1)
        for index in range(1, len(deg)):
            deg[index] += deg[index - 1]
        return deg

    def turned(self, start, end):
        limit = self.run.ticks
        return self.deg[min(limit, max(0, end - self.run.start))] - self.deg[min(limit, max(0, start - self.run.start))]

    def look(self, tick):
        """Yaw and pitch at the end of a tick."""
        samples = self.run.samples
        index = min(len(samples), bisect.bisect_right(samples, tick + 1e-6, key=lambda sample: sample[0])) - 1
        return samples[max(0, index)][1:]

    def eye(self, tick):
        cam = self.run.cam
        index = bisect.bisect_right(cam, tick, key=lambda entry: entry[0]) - 1
        return cam[max(0, index)][2:5]

    def _gaps(self):
        """Every stretch without a dig that pays off: (start, end)."""
        gaps, since = [], None
        for index, name in enumerate(self.category + ['dig']):
            if name != 'dig' and since is None:
                since = index
            elif name == 'dig' and since is not None:
                gaps.append((since + self.run.start, index + self.run.start))
                since = None
        return gaps

    def _turns(self):
        """From one dig to the next at the same place (nothing but aiming in between): the pause and the camera's way."""
        run = self.run
        marks = [(tick, kind, data) for tick, kind, data in run.events if kind in ('glance', 'hesitate', 'target')]
        turns = []
        for before, after in zip(self.digs, self.digs[1:]):
            if before.outcome != 'broken' or after.start < before.end:
                continue
            between = self.category[before.end - run.start:after.start - run.start]
            if any(name not in ('aim', 'futile') for name in between):
                continue
            turn = {'broken': before.end, 'dig': after.start, 'pause': after.start - before.end, 'glance': 0, 'hesitate': 0,
                    'aim': None, 'from': before, 'to': after}
            for tick, kind, data in marks:
                if before.end <= tick <= after.start:
                    if kind == 'target':
                        turn['aim'] = data['aim']
                    else:
                        turn[kind] += data['ticks']
            if self.deg is not None:
                yaw0, pitch0 = self.look(before.start)
                yaw1, pitch1 = self.look(after.start)
                turn['path'] = self.turned(before.start, after.start)
                turn['direct'] = angle(yaw0, pitch0, yaw1, pitch1)
                turn['over'], turn['over_ticks'] = self._overshoot(turn)
            turns.append(turn)
        return turns

    def _overshoot(self, turn):
        """How far (degrees) the camera swung past the aim point on its way there, and the ticks until it dug after that."""
        if turn['aim'] is None:
            return 0.0, 0
        begin, end = turn['broken'], turn['dig']
        yaw0, pitch0 = self.look(begin)
        ex, ey, ez = self.eye(end)
        ax, ay, az = turn['aim']
        yaw1, pitch1 = rotation_to(ax - ex, ay - ey, az - ez)
        scale = math.cos(math.radians((pitch0 + pitch1) / 2))
        dy, dp = wrap(yaw1 - yaw0) * scale, pitch1 - pitch0
        distance = math.hypot(dy, dp)
        if distance < 3.0:
            return 0.0, 0
        samples = self.run.samples
        index = bisect.bisect_left(samples, begin, key=lambda sample: sample[0])
        most, crossed = 0.0, None
        while index < len(samples) and samples[index][0] <= end + 4:
            at, yaw, pitch = samples[index]
            along = (wrap(yaw - yaw0) * scale * dy + (pitch - pitch0) * dp) / distance
            if along > distance and crossed is None:
                crossed = at
            most = max(most, along - distance)
            index += 1
        if most < OVERSHOOT_DEGREES:
            return 0.0, 0
        return most, max(0, round(end - crossed))


def wrap(degrees):
    return (degrees + 180.0) % 360.0 - 180.0


def direction(yaw, pitch):
    yaw, pitch = math.radians(yaw), math.radians(pitch)
    return -math.sin(yaw) * math.cos(pitch), -math.sin(pitch), math.cos(yaw) * math.cos(pitch)


def angle(yaw0, pitch0, yaw1, pitch1):
    """Degrees between two looks; the chord keeps the tiny steps between two frames exact."""
    if yaw0 == yaw1 and pitch0 == pitch1:
        return 0.0
    a, b = direction(yaw0, pitch0), direction(yaw1, pitch1)
    return math.degrees(2 * math.asin(min(1.0, math.dist(a, b) / 2)))


def rotation_to(dx, dy, dz):
    return math.degrees(math.atan2(-dx, dz)), -math.degrees(math.atan2(dy, math.hypot(dx, dz)))


class Flow:
    """How camera and feet move while mining, in FLOW_RATE pictures per second; from a bot's run or a player's video.

    `stretches` are lists of pictures without a break in between: (yaw, pitch, x, z, movement key down).
    """

    def __init__(self, stretches):
        self.stretches = [stretch for stretch in stretches if len(stretch) > 1]
        self.seconds = sum(len(stretch) - 1 for stretch in self.stretches) / FLOW_RATE
        self.speeds, self.rests, self.bursts, moving = [], [], [], 0
        for stretch in self.stretches:
            steps = list(zip(stretch, stretch[1:]))
            speeds = [angle(a[0], a[1], b[0], b[1]) * FLOW_RATE for a, b in steps]
            ways = [math.hypot(b[2] - a[2], b[3] - a[3]) for a, b in steps]
            self.speeds += speeds
            moving += sum(1 for way in ways if way * FLOW_RATE > MOVING_BLOCKS)
            self.rests += [(end - start) / FLOW_RATE for start, end in stretches_of(speed < REST_DEGREES for speed in speeds)
                           if (end - start) / FLOW_RATE >= REST_SECONDS - 1e-9]
            held = []
            for start, end in stretches_of(picture[4] for picture in stretch):
                if held and (start - held[-1][1]) / FLOW_RATE <= BURST_GAP_SECONDS:
                    held[-1][1] = end
                else:
                    held.append([start, end])
            for index, (start, end) in enumerate(held):
                # The way of a burst goes on until the body stands or the next one begins.
                until = held[index + 1][0] if index + 1 < len(held) else len(ways)
                self.bursts.append(((end - start) / FLOW_RATE, sum(ways[start:until])))
        self.moving = moving

    def numbers(self):
        if not self.speeds:
            return {}
        lengths, ways = [length for length, _ in self.bursts], [way for _, way in self.bursts]
        return {
            'cam_rest': 100.0 * sum(1 for speed in self.speeds if speed < REST_DEGREES) / len(self.speeds),
            'cam_rest_p99': percentile(self.rests, 0.99) or 0.0,
            'cam_p50': median(self.speeds), 'cam_p95': percentile(self.speeds, 0.95),
            'moving': 100.0 * self.moving / len(self.speeds),
            'bursts_per_min': 60.0 * len(self.bursts) / self.seconds,
            'burst_time': median(lengths), 'burst_time_max': max(lengths, default=None), 'burst_way': median(ways),
        }


def flow_of_run(run):
    """The bot's pictures while it mines: the camera between its samples, the body between two ticks."""
    stretches, before, at, near = [], None, 0.0, 0
    samples = run.samples
    for entry in run.cam:
        tick, mining = entry[0], entry[1] == 'MINING'
        if not mining:
            before = None
            continue
        if before is None or tick != before[0] + 1:
            stretches.append([])
            before, at = entry, float(tick)
        while at <= tick:
            while near + 1 < len(samples) and samples[near + 1][0] <= at:
                near += 1
            (t0, yaw0, pitch0), (t1, yaw1, pitch1) = samples[near], samples[min(near + 1, len(samples) - 1)]
            turned = min(1.0, max(0.0, (at - t0) / (t1 - t0))) if t1 > t0 else 0.0
            walked = at - before[0]
            stretches[-1].append((yaw0 + (yaw1 - yaw0) * turned, pitch0 + (pitch1 - pitch0) * turned, before[2] + (entry[2] - before[2]) * walked,
                                  before[4] + (entry[4] - before[4]) * walked, entry[7] & MOVEMENT_KEYS != 0))
            at += TICKS_PER_SECOND / FLOW_RATE
        before = entry
    return Flow(stretches)


def hand_numbers(path):
    """The numbers of a player mining by hand: a video measured picture by picture (la_trace_30fps.csv)."""
    with open(path, encoding='utf-8', newline='') as handle:
        rows = list(csv.DictReader(handle))
    values = {key: None for key, *_ in METRICS}
    values.update(Flow([[(float(row['yaw']), float(row['pitch']), float(row['eye_x']), float(row['eye_z']), bool(row['keys'])) for row in rows]]).numbers())
    values['eye_to_block'] = median([float(row['dist']) for row in rows if row['dist'] and float(row['dist']) <= 4.5])
    values['shares'] = {name: None for name in CATEGORIES}
    return values


def stretches_of(flags):
    """(start, end) of every run of true flags."""
    found, since, index = [], None, -1
    for index, flag in enumerate(flags):
        if flag and since is None:
            since = index
        elif not flag and since is not None:
            found.append((since, index))
            since = None
    if since is not None:
        found.append((since, index + 1))
    return found


def ray_to_block(eye, yaw, pitch, block):
    """Blocks from the eye to where the crosshair enters `block`; None when it does not point at it."""
    near, far = 0.0, math.inf
    for from_, along, low in zip(eye, direction(yaw, pitch), block):
        if abs(along) < 1e-9:
            if not low <= from_ <= low + 1:
                return None
            continue
        a, b = (low - from_) / along, (low + 1 - from_) / along
        near, far = max(near, min(a, b)), min(far, max(a, b))
    return near if near <= far else None


def percentile(values, share):
    """Nearest-rank percentile, None for no values."""
    if not values:
        return None
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, max(0, math.ceil(len(ordered) * share) - 1))]


def median(values):
    return statistics.median(values) if values else None


# ── Numbers ──────────────────────────────────────────────────────────

# key, group, label, unit (min, n, pct, deg, degs, s, text), better (-1 less, 1 more, 0 neither), what it says (page)
METRICS = [
    ('ore_per_min', 'yield', 'Erz pro Minute', 'n1', 1, 'Alle Blöcke, die er bekommt, geteilt durch die Laufzeit.'),
    ('mined_per_min', 'yield', 'davon selbst abgebaut', 'n1', 1, 'Blöcke, die er mit dem Drill fertig gegraben hat, pro Minute.'),
    ('spread_per_min', 'yield', 'davon Mining Spread', 'n1', 1, 'Nachbarblöcke, die beim Abbauen mitgehen, pro Minute.'),
    ('pick_per_min', 'yield', 'davon Pickobulus', 'n1', 1, 'Blöcke, die Pickobulus getroffen hat, pro Minute.'),
    ('mined', 'yield', 'Abgebaute Blöcke', 'n', 1, 'Anzahl im ganzen Lauf, ohne Spread und Pickobulus.'),
    ('throws', 'yield', 'Pickobulus-Würfe', 'n', 0, 'Anzahl im ganzen Lauf.'),
    ('blocks_per_throw', 'yield', 'Blöcke pro Wurf', 'n1', 1, 'Pickobulus-Blöcke geteilt durch Würfe.'),
    ('dig_time', 'pace', 'Grabzeit pro Block', 's', -1, 'Vom Start des Digs bis der Block weg ist (mittlerer Block).'),
    ('dig_expected', 'pace', 'Nötige Grabzeit', 's', 0, 'So lange braucht der Block bei seinem Mining Speed.'),
    ('dig_extra', 'pace', 'Zu lange gegraben', 'pct', -1, 'So viel der Laufzeit dauern die Digs länger als die nötige Grabzeit.'),
    ('pause', 'pace', 'Pause zwischen zwei Blöcken', 's', -1, 'Block kaputt bis nächster Dig, am selben Platz (mittlerer Wert).'),
    ('pause_p90', 'pace', 'Pause, langsames Zehntel', 's', -1, 'Jede zehnte Pause ist so lang oder länger.'),
    ('gap_all_p90', 'pace', 'Pause mit Wegen, langsames Zehntel', 's', -1, 'Wie oben, aber mit Pickobulus, Laufen und Warpen dazwischen.'),
    ('idle_per_block', 'pace', 'Zeit ohne Ertrag pro Block', 's', -1, 'Alles außer Graben mit Ertrag, geteilt durch selbst abgebaute Blöcke.'),
    ('turn_per_block', 'camera', 'Drehung pro Block', 'deg', -1, 'Alle Kamerabewegung im Abbau-Modus, geteilt durch selbst abgebaute Blöcke.'),
    ('turn_waste', 'camera', 'Unnötige Drehung', 'pct', -1, 'So viel vom Weg der Kamera war länger als der direkte Winkel von Dig zu Dig.'),
    ('turn_speed', 'camera', 'Drehtempo beim Zielwechsel', 'degs', 1, 'Direkter Winkel geteilt durch die Pause, bei Zielwechseln ab 5 Grad.'),
    ('glances', 'camera', 'Blicke zur Seite', 'n', -1, 'Absichtliche kurze Blicke weg vom Erz.'),
    ('glance_cost', 'camera', 'Zeit durch Blicke zur Seite', 's', -1, 'Pause mit Blick zur Seite minus normale Pause, zusammengezählt.'),
    ('hesitations', 'camera', 'Zögern', 'n', -1, 'Absichtliche Pausen vor einer großen Drehung.'),
    ('hesitate_cost', 'camera', 'Zeit durch Zögern', 's', -1, 'Ticks, die er dabei stillhält, zusammengezählt.'),
    ('overshoots', 'camera', 'Überschwinger', 'n', -1, 'Kamera mindestens 1 Grad über den Zielpunkt hinaus und zurück.'),
    ('overshoot_cost', 'camera', 'Zeit durch Überschwingen', 's', -1, 'Vom Überschreiten des Zielpunkts bis der Dig beginnt, zusammengezählt.'),
    ('off_target', 'camera', 'Vom Block abgerutscht', 'n', -1, 'Fadenkreuz verließ den Block mitten im Graben.'),
    ('cam_rest', 'flow', 'Kamera steht', 'pct', -1, 'Anteil der Zeit unter 3 Grad pro Sekunde, nur beim Abbauen.'),
    ('cam_rest_p99', 'flow', 'Längster Stillstand der Kamera', 's', -1, 'Nur jeder hundertste Stillstand dauert länger.'),
    ('cam_p50', 'flow', 'Kameratempo, mittleres', 'degs', 0, 'Die halbe Zeit dreht sie langsamer, die halbe schneller.'),
    ('cam_p95', 'flow', 'Kameratempo, schnellstes Zwanzigstel', 'degs', 0, 'Ein Zwanzigstel der Zeit dreht sie so schnell oder schneller.'),
    ('moving', 'flow', 'Körper in Bewegung', 'pct', 0, 'Anteil der Zeit über 0,4 Blöcke pro Sekunde, nur beim Abbauen.'),
    ('bursts_per_min', 'flow', 'Schübe pro Minute', 'n1', 0, 'Wie oft er eine Lauftaste drückt. Lücken bis 0,15 s zählen nicht als neuer Schub.'),
    ('burst_time', 'flow', 'Dauer eines Schubs', 's', 0, 'So lange ist die Lauftaste unten (mittlerer Schub).'),
    ('burst_time_max', 'flow', 'Längster Schub', 's', -1, 'So lange war eine Lauftaste höchstens unten.'),
    ('burst_way', 'flow', 'Weg eines Schubs', 'blocks', 0, 'Mit Ausrollen (mittlerer Schub).'),
    ('eye_to_block', 'flow', 'Auge zum Block', 'blocks', 0, 'Abstand beim Graben (mittlerer Block).'),
    ('slip', 'flow', 'Fadenkreuz neben dem Block', 'pct', -1, 'Anteil der Grab-Ticks, in denen er am Block vorbeischaut.'),
    ('warps', 'travel', 'Warps', 'n', 0, 'Etherwarp und Transmission, ohne /warp.'),
    ('warps_failed', 'travel', 'davon gescheitert', 'n', -1, 'Nicht am geplanten Platz gelandet, abgelehnt oder abgebrochen.'),
    ('warp_time', 'travel', 'Dauer eines Warps', 's', -1, 'Vom Entschluss bis zur Landung (mittlerer Warp).'),
    ('trips', 'travel', 'Platzwechsel', 'n', 0, 'Wege zu einem neuen Abbauplatz.'),
    ('trip_time', 'travel', 'Dauer eines Platzwechsels', 's', -1, 'Vom letzten Block am alten bis zum ersten Dig am neuen Platz (mittlerer Wert).'),
    ('stops', 'travel', 'Failsafe-Stopps', 'n', -1, 'Der Bot hat sich selbst abgeschaltet.'),
]
GROUPS = {'yield': 'Ausbeute', 'pace': 'Tempo', 'camera': 'Kamera', 'flow': 'Fluss von Kamera und Füßen', 'travel': 'Wege und Warps'}

# What a Mithril run along a vein is measured against (low, high), from la mining by hand; None = no limit on that side.
TARGETS = {
    'mined_per_min': (110, None), 'turn_per_block': (40, 60), 'cam_rest': (None, 15), 'cam_rest_p99': (None, 0.35), 'cam_p50': (55, 95),
    'cam_p95': (250, 380), 'moving': (30, 60), 'bursts_per_min': (20, 45), 'burst_time': (0.3, 0.7), 'burst_time_max': (None, 0.8),
    'burst_way': (1, 4), 'eye_to_block': (2.6, 3.6), 'slip': (None, 2),
}


def pickobulus_blocks(run):
    """(blocks, exact): what the sim server counted, else the blocks seen going around a throw, else the bot's guess."""
    counted = [data['blocks'] for _, kind, data in run.events if kind == 'sim_ability']
    if counted:
        return sum(counted), True
    return logged_throws(run) if run.cam else (sum(blocks for _, _, blocks in throws_of(run)), False)


def throws_of(run):
    """Every throw that went out: (tick it was used, centre, blocks the bot expected)."""
    found, aimed = [], None
    for tick, kind, data in run.events:
        if kind == 'ability':
            aimed = data
        elif kind == 'ability_end' and data['ok'] and aimed is not None:
            found.append((tick, aimed['pos'], aimed['blocks']))
            aimed = None
    return found


def logged_throws(run):
    """Blocks that went (to bedrock or air) around each throw, without the ones the bot dug itself."""
    dug = {data['pos'] for _, kind, data in run.events if kind == 'broken' and data['took'] is not None}
    total = 0
    for tick, centre, _ in throws_of(run):
        near = [change for change in run.blocks if tick - 20 <= change[0] <= tick + 60 and math.dist(change[1:4], centre) <= THROW_BLOCKS]
        own = {(x, y, z) for at, x, y, z, _ in near if (x, y, z) in dug and at > tick + 20}
        total += len({(x, y, z) for _, x, y, z, block in near if block in ('bedrock', 'air')} - own)
    return total, True


def spread_blocks(run):
    """Blocks Mining Spread took along: what the sim server counted, else what went around each dug block in the same moment."""
    counted = [data['spread'] for _, kind, data in run.events if kind == 'sim_break']
    if counted:
        return sum(counted)
    if not run.blocks:
        return None
    dug = [(tick, data['pos']) for tick, kind, data in run.events if kind == 'broken' and data['took'] is not None]
    throws = throws_of(run)
    ticks = [change[0] for change in run.blocks]
    taken = set()
    for tick, pos in dug:
        for change in run.blocks[bisect.bisect_left(ticks, tick - 2):bisect.bisect_right(ticks, tick + 1)]:
            at, cell = change[0], change[1:4]
            if change[4] in ('bedrock', 'air') and cell != pos and math.dist(cell, pos) <= SPREAD_BLOCKS and not any(
                    throw - 20 <= at <= throw + 60 and math.dist(cell, centre) <= THROW_BLOCKS for throw, centre, _ in throws):
                taken.add((at, cell))
    return len(taken - set(dug))


def numbers(story):
    """Every metric of METRICS plus the shares; None where the log cannot tell."""
    run = story.run
    minutes = run.ticks / TICKS_PER_MINUTE
    broken = [dig for dig in story.digs if dig.outcome == 'broken']
    sim_breaks = sum(1 for _, kind, _ in run.events if kind == 'sim_break')
    mined = sim_breaks or len(broken)
    pick, pick_exact = pickobulus_blocks(run)
    spread = spread_blocks(run)
    throws = sum(1 for _, kind, data in run.events if kind == 'ability_end' and data['ok'])
    counts = {name: story.category.count(name) for name in CATEGORIES}
    shares = {name: 100.0 * count / run.ticks for name, count in counts.items()}
    pauses = [turn['pause'] for turn in story.turns]
    calm = median([turn['pause'] for turn in story.turns if not turn['glance'] and not turn['hesitate']]) or 0
    all_pauses = []
    for dig in broken:
        following = next((other.start for other in story.digs if other.start >= dig.end), None)
        if following is not None:
            all_pauses.append(following - dig.end)
    seconds = lambda ticks: None if ticks is None else ticks / TICKS_PER_SECOND
    glances = [turn for turn in story.turns if turn['glance']]
    values = {
        'minutes': minutes,
        'ore_per_min': (mined + (spread or 0) + pick) / minutes, 'mined_per_min': mined / minutes,
        'spread_per_min': None if spread is None else spread / minutes, 'pick_per_min': pick / minutes,
        'mined': mined, 'throws': throws, 'blocks_per_throw': pick / throws if throws else None, 'pick_exact': pick_exact,
        'dig_time': seconds(median([dig.end - dig.start for dig in broken])),
        'dig_expected': seconds(median([dig.expected for dig in broken if dig.expected])),
        'dig_extra': 100.0 * sum(max(0, dig.end - dig.start - dig.expected) for dig in broken if dig.expected) / run.ticks,
        'pause': seconds(median(pauses)), 'pause_p90': seconds(percentile(pauses, 0.9)),
        'gap_all_p90': seconds(percentile(all_pauses, 0.9)),
        'idle_per_block': (run.ticks - counts['dig']) / TICKS_PER_SECOND / mined if mined else None,
        'turn_per_block': None, 'turn_waste': None, 'turn_speed': None,
        'glances': sum(1 for _, kind, _ in run.events if kind == 'glance'),
        'glance_cost': sum(max(0, turn['pause'] - calm) for turn in glances) / TICKS_PER_SECOND,
        'hesitations': sum(1 for _, kind, _ in run.events if kind == 'hesitate'),
        'hesitate_cost': sum(data['ticks'] for _, kind, data in run.events if kind == 'hesitate') / TICKS_PER_SECOND,
        'overshoots': None, 'overshoot_cost': None,
        'off_target': sum(1 for _, kind, _ in run.events if kind == 'off'),
        'stops': 1 if run.stop_cause == 'failsafe' else 0,
        'shares': shares, 'ticks': counts,
    }
    if story.deg is not None:
        mining = 0.0
        for index, name in enumerate(story.category):
            if name in ('dig', 'aim', 'futile'):
                mining += story.deg[index + 1] - story.deg[index]
        path = sum(turn['path'] for turn in story.turns)
        # Turns are timed over the pause only, so slow drifts during a dig do not count as speed.
        speeds = [turn['direct'] / (turn['pause'] / TICKS_PER_SECOND) for turn in story.turns if turn['direct'] >= 5 and turn['pause'] > 0]
        over = [turn for turn in story.turns if turn['over'] >= OVERSHOOT_DEGREES]
        values.update({
            'turn_per_block': mining / mined if mined else None,
            'turn_waste': 100.0 * sum(max(0.0, turn['path'] - turn['direct']) for turn in story.turns) / path if path else None,
            'turn_speed': median(speeds),
            'overshoots': len(over), 'overshoot_cost': sum(turn['over_ticks'] for turn in over) / TICKS_PER_SECOND,
        })
    values.update({key: None for key, group, *_ in METRICS if group == 'flow'})
    if len(run.samples) > 1:
        values.update(flow_of_run(run).numbers())
        # The game reaches from where the eyes were at the end of the tick before, with the look of this one.
        aims = [ray_to_block(story.eye(tick - 1), *story.look(tick), dig.pos) for dig in broken for tick in range(dig.start, dig.end)]
        hits = [distance for distance in aims if distance is not None]
        values.update({'eye_to_block': median(hits), 'slip': 100.0 * (len(aims) - len(hits)) / len(aims) if aims else None})
    hops = [warp for warp in story.warps if warp.kind != 'camp']
    trips = trip_times(story)
    values.update({
        'warps': len(hops), 'warps_failed': sum(1 for warp in hops if warp.outcome != 'landed'),
        'warp_time': seconds(median([warp.end - warp.start for warp in hops if warp.outcome == 'landed'])),
        'trips': len(trips), 'trip_time': seconds(median(trips)),
    })
    return values


def trip_times(story):
    """Ticks from the last dig before each walk to the first dig after it."""
    times = []
    for start, end in story.gaps:
        if any(name == 'walk' for name in story.category[start - story.run.start:end - story.run.start]):
            times.append(end - start)
    return times


# ── Texts of the page ────────────────────────────────────────────────

FAMILY_NAMES = {
    'glacite': 'Glacite', 'umber': 'Umber', 'tungsten': 'Tungsten', 'gemstone:blue': 'Aquamarin', 'gemstone:brown': 'Citrin',
    'gemstone:green': 'Peridot', 'gemstone:black': 'Onyx', 'gemstone:light_blue': 'Saphir', 'gemstone:red': 'Rubin',
    'gemstone:purple': 'Amethyst', 'gemstone:lime': 'Jade', 'gemstone:orange': 'Bernstein', 'gemstone:yellow': 'Topas',
    'gemstone:magenta': 'Jasper', 'gemstone:white': 'Opal', 'mithril': 'Mithril', 'titanium': 'Titan',
}
BLOCK_NAMES = {
    'snow_block': 'Schneeblock', 'packed_ice': 'Packeis', 'ice': 'Eis', 'bedrock': 'Bedrock', 'infested_stone': 'Glacite-Stein',
    'stone': 'Stein', 'clay': 'Ton', 'infested_cobblestone': 'Bruchstein', 'cobblestone': 'Bruchstein', 'smooth_stone': 'Glatter Stein',
    'polished_andesite': 'Andesit, poliert', 'andesite': 'Andesit', 'granite': 'Granit', 'polished_granite': 'Granit, poliert',
    'diorite': 'Diorit', 'gravel': 'Kies', 'dirt': 'Erde', 'coarse_dirt': 'Grobe Erde', 'terracotta': 'Terrakotta', 'water': 'Wasser',
    'stone_bricks': 'Steinziegel', 'stone_brick': 'Steinziegel', 'smooth_red_sandstone': 'Roter Sandstein',
    'sea_lantern': 'Seelaterne', 'prismarine': 'Prismarin', 'prismarine_bricks': 'Prismarinziegel', 'dark_prismarine': 'Dunkler Prismarin',
}
DYE_NAMES = {
    'white': 'weiß', 'orange': 'orange', 'magenta': 'magenta', 'light_blue': 'hellblau', 'yellow': 'gelb', 'lime': 'hellgrün', 'pink': 'rosa',
    'gray': 'grau', 'light_gray': 'hellgrau', 'cyan': 'türkis', 'purple': 'violett', 'blue': 'blau', 'brown': 'braun', 'green': 'grün',
    'red': 'rot', 'black': 'schwarz',
}
DYED_NAMES = {'stained_glass': 'Glas', 'stained_glass_pane': 'Glasscheibe', 'wool': 'Wolle', 'terracotta': 'Terrakotta', 'carpet': 'Teppich'}


def family_name(family):
    return FAMILY_NAMES.get(family, family.replace('gemstone:', '').replace('_', ' ').capitalize() if family else 'Block')


def block_name(name, properties=None):
    if name == 'snow':
        layers = int((properties or {}).get('layers', 1))
        return f'Schnee, {layers} {"Lage" if layers == 1 else "Lagen"}'
    if name.endswith('_slab') and (properties or {}).get('type', 'bottom') != 'double':
        return f'Stufe ({block_name(name[:-5])})'
    if name.endswith('_stairs'):
        return f'Treppe ({block_name(name[:-7])})'
    for dye, dye_name in DYE_NAMES.items():
        if name.startswith(dye + '_') and name[len(dye) + 1:] in DYED_NAMES:
            return f'{DYED_NAMES[name[len(dye) + 1:]]} ({dye_name})'
    return BLOCK_NAMES.get(name, name.replace('_', ' '))


def count(number, one, many):
    return f'{number} {one if number == 1 else many}'


def gap_text(story, start, end):
    """Why no dig paid off between two ticks, in a few words, the most expensive part first."""
    run = story.run
    category = story.category[start - run.start:end - run.start]
    parts = []

    def part(name, text):
        ticks = category.count(name)
        if ticks:
            parts.append((ticks, text))

    digs = [dig for dig in story.digs if dig.outcome != 'broken' and start <= dig.start < end]
    given_up = [dig for dig in digs if dig.outcome == 'given_up']
    if given_up:
        where = len({dig.pos for dig in given_up})
        part('futile', f'{len(given_up)}-mal an {count(where, "Block", "Blöcken")} gegraben, {"der nie kaputt ging" if where == 1 else "die nie kaputt gingen"}')
    else:
        part('futile', count(len(digs), 'abgebrochener Dig', 'abgebrochene Digs'))
    warps = [warp for warp in story.warps if start <= warp.start < end]
    camp = [warp for warp in warps if warp.kind == 'camp']
    hops = [warp for warp in warps if warp.kind != 'camp']
    failed = sum(1 for warp in hops if warp.outcome != 'landed')
    if hops or camp:
        text = count(len(hops), 'Warp', 'Warps') if hops else ''
        if failed:
            text += f', davon {failed} gescheitert'
        if camp:
            text = (text + ' und ' if text else '') + 'Rückwarp ins Base Camp'
        part('warp', text)
    part('walk', 'laufen')
    part('ability', 'Pickobulus')
    part('wait', 'warten auf Ziel oder Weg')
    quirks = []
    if any(kind == 'glance' and start <= tick < end for tick, kind, _ in run.events):
        quirks.append('Blick zur Seite')
    if any(kind == 'hesitate' and start <= tick < end for tick, kind, _ in run.events):
        quirks.append('Zögern')
    part('aim', 'drehen' + (' (' + ', '.join(quirks) + ')' if quirks else ''))
    parts.sort(key=lambda entry: -entry[0])
    text = ', '.join(entry[1] for entry in parts[:4])
    return text[:1].upper() + text[1:]


WARP_NAMES = {'etherwarp': 'Etherwarp', 'transmission': 'Transmission', 'camp': '/warp camp'}
WARP_OUTCOMES = {
    'landed': 'gelandet', 'failed': 'abgebrochen', 'refused': 'vom Server abgelehnt', 'elsewhere': 'daneben gelandet',
    'stopped': 'Failsafe', 'open': 'offen',
}


def stop_text(run):
    if not run.stop_reason:
        return 'Das Log endet, ohne dass der Bot gestoppt hat.'
    who = {'failsafe': 'Failsafe', 'user': 'Von Hand gestoppt', 'end': 'Normal beendet'}.get(run.stop_cause, run.stop_cause)
    return f'{who}: {run.stop_reason}'


def page_events(story):
    """The marks on the timeline: [tick, type, title, detail, main?]; main ones are the stops of the previous/next buttons."""
    run = story.run
    events = []
    for warp in story.warps:
        where = f' auf {warp.ground}' if warp.ground else ''
        detail = f'{WARP_OUTCOMES.get(warp.outcome, warp.outcome)}{where} nach {seconds_text(warp.end - warp.start)}'
        if warp.outcome not in ('landed', 'stopped') and warp.detail:
            detail += f': {warp.detail}'
        good = warp.outcome == 'landed'
        events.append([warp.start, 'warp' if good else 'warpfail', WARP_NAMES[warp.kind], detail, 1])
    throw = None
    for tick, kind, data in run.events:
        if kind == 'ability':
            throw = [tick, 'ability', 'Pickobulus', f'{data["blocks"]} Blöcke im Ziel', 1]
            events.append(throw)
        elif kind == 'sim_ability' and throw is not None:
            throw[3] = f'{data["blocks"]} Blöcke getroffen'
        elif kind == 'glance':
            events.append([tick, 'glance', 'Blick zur Seite', f'{seconds_text(data["ticks"])} weg vom Erz', 0])
        elif kind == 'hesitate':
            events.append([tick, 'hesitate', 'Zögern', f'{seconds_text(data["ticks"])} vor der Drehung', 0])
        elif kind == 'drop' and 'not broken after' in data['why']:
            if not events or events[-1][:2] != [tick, 'giveup']:
                events.append([tick, 'giveup', 'Block aufgegeben', 'Ging trotz langem Graben nicht kaputt', 1])
    for turn in detours(story):
        events.append([turn['broken'], 'detour', 'Umweg der Kamera', detour_text(turn), 1])
    if run.stop is not None:
        events.append([run.stop, 'stop' if run.stop_cause == 'failsafe' else 'end',
                       'Failsafe' if run.stop_cause == 'failsafe' else 'Ende', run.stop_reason, 1])
    events.sort(key=lambda event: event[0])
    return events


def seconds_text(ticks):
    return f'{ticks / TICKS_PER_SECOND:.2f}'.replace('.', ',') + ' s'


def detours(story):
    """Turns between two digs whose way was much longer than the direct angle, the worst first."""
    if story.deg is None:
        return []
    found = [turn for turn in story.turns
             if turn['path'] - turn['direct'] >= DETOUR_MIN_DEGREES and turn['path'] - turn['direct'] >= DETOUR_MIN_SHARE * turn['path']]
    return sorted(found, key=lambda turn: turn['direct'] - turn['path'])


def detour_text(turn):
    return f'{turn["path"]:.0f}° gedreht, {turn["direct"]:.0f}° hätten gereicht'


# ── Terrain ──────────────────────────────────────────────────────────

SOLID, GLASS, GLOW, LIQUID = 0, 1, 2, 3
ROCK, ICE, SNOW, BRICK, PLANK, PANE = 0, 1, 2, 3, 4, 5

DYES = {  # wool, terracotta, glass
    'white': ('e9ecec', 'd1b2a1', 'f4f8fa'), 'orange': ('f07613', 'a15325', 'e08a35'), 'magenta': ('bd44b3', '95586c', 'c25cc0'),
    'light_blue': ('3aafd9', '716c89', '6fb4e6'), 'yellow': ('f8c527', 'ba8523', 'e8cf3e'), 'lime': ('70b919', '677534', '84cf2c'),
    'pink': ('ed8dac', 'a14e4e', 'ee8fb0'), 'gray': ('3e4447', '392a23', '4f5357'), 'light_gray': ('8e8e86', '876a61', 'a5a9a6'),
    'cyan': ('158991', '565b5b', '4a90a8'), 'purple': ('792aac', '764656', '9050d0'), 'blue': ('35399d', '4a3b5b', '3557c8'),
    'brown': ('724728', '6b4632', '96643a'), 'green': ('546d1b', '4c532a', '5d8a2e'), 'red': ('a02722', '8f3d2e', 'c83c38'),
    'black': ('141519', '2a1c17', '232028'),
}
WOODS = {  # planks, log
    'oak': ('a2824e', '6d5532'), 'spruce': ('725430', '3a2510'), 'birch': ('c0af79', 'd8d7d2'), 'jungle': ('a07350', '554319'),
    'acacia': ('a85a32', '676057'), 'dark_oak': ('432b14', '3c2e1a'),
}
COLORS = {
    'stone': ('7e7f80', ROCK), 'infested_stone': ('747a84', ROCK), 'bedrock': ('2f3136', ROCK), 'packed_ice': ('a3c6fb', ICE),
    'blue_ice': ('74a8fd', ICE), 'ice': ('9cc0fc', ICE), 'snow_block': ('cfdbe6', SNOW), 'snow': ('e2eaf1', SNOW),
    'clay': ('a0a6b3', ROCK), 'terracotta': ('985e43', ROCK), 'smooth_red_sandstone': ('b5611f', ROCK),
    'infested_cobblestone': ('8b8f98', BRICK), 'cobblestone': ('807f80', BRICK), 'mossy_cobblestone': ('6e765f', BRICK),
    'smooth_stone': ('9f9f9f', ROCK), 'andesite': ('888889', ROCK), 'polished_andesite': ('848786', ROCK), 'granite': ('956755', ROCK),
    'polished_granite': ('9a6b59', ROCK), 'diorite': ('bdbcbd', ROCK), 'polished_diorite': ('c1c1c3', ROCK), 'gravel': ('847f7f', ROCK),
    'dirt': ('866043', ROCK), 'coarse_dirt': ('775540', ROCK), 'grass_block': ('6f8f45', ROCK), 'soul_sand': ('513e33', ROCK),
    'prismarine': ('639c97', ROCK), 'prismarine_bricks': ('63ab9e', BRICK), 'dark_prismarine': ('345c4c', BRICK),
    'stone_bricks': ('7b7a7b', BRICK), 'stone_brick': ('7b7a7b', BRICK), 'nether_brick': ('2c161b', BRICK), 'quartz': ('ebe5de', ROCK),
    'coal_block': ('131313', ROCK), 'emerald_block': ('2acb58', ROCK), 'gold_block': ('f6d03e', ROCK), 'lapis_block': ('1f438c', ROCK),
    'bookshelf': ('7a5f3a', PLANK), 'crafting_table': ('80633c', PLANK), 'chest': ('96692b', PLANK), 'hopper': ('4a4a4b', ROCK),
    'cauldron': ('4a494a', ROCK), 'anvil': ('484848', ROCK), 'iron_bars': ('898c8b', ROCK), 'iron_trapdoor': ('c9c8c8', ROCK),
    'rail': ('7d705a', ROCK), 'sponge': ('c4c04b', ROCK), 'melon': ('72921e', ROCK), 'tnt': ('b5503f', ROCK), 'player_head': ('8a6a4a', ROCK),
    'torch': ('ffd070', ROCK), 'wall_torch': ('ffd070', ROCK), 'glowstone': ('f0c878', ROCK), 'sea_lantern': ('cfe6de', ROCK),
    'fire': ('ff9a30', ROCK), 'lava': ('e0611a', ROCK), 'water': ('3a62c0', ICE), 'ladder': ('7c6035', PLANK),
    'stone_button': ('7e7e7e', ROCK), 'lever': ('6b5a42', ROCK), 'tripwire_hook': ('8a7a62', ROCK), 'redstone_wire': ('8a1010', ROCK),
    'light_weighted_pressure_plate': ('f6d03e', ROCK), 'heavy_weighted_pressure_plate': ('dcdcdc', ROCK), 'flower_pot': ('7c4535', ROCK),
}
GLOWING = {'torch', 'wall_torch', 'glowstone', 'sea_lantern', 'fire', 'lava'}
SHAPE_SUFFIXES = ('_stairs', '_slab', '_wall_sign', '_wall', '_fence_gate', '_fence', '_trapdoor', '_door', '_button')
INVISIBLE = {'air', 'cave_air', 'void_air', 'barrier', 'light', 'structure_void'}
FULL = ((0, 0, 0, 16, 16, 16),)


def colour(name):
    """(hex colour, surface pattern) of a block id; flat colours of our own, no game textures."""
    if name in COLORS:
        return COLORS[name]
    for suffix in SHAPE_SUFFIXES:
        if name.endswith(suffix):
            base = name[:-len(suffix)]
            for candidate in (base, base + 's', base + '_block'):
                if candidate in COLORS:
                    return COLORS[candidate]
            if base in WOODS:
                return WOODS[base][0], PLANK
            break
    for wood in sorted(WOODS, key=len, reverse=True):
        if name.startswith(wood + '_'):
            rest = name[len(wood) + 1:]
            return WOODS[wood][1 if rest in ('log', 'wood') else 0] if rest != 'leaves' else '4c6b2c', PLANK if rest != 'leaves' else ROCK
    for dye in sorted(DYES, key=len, reverse=True):
        if name.startswith(dye + '_'):
            rest = name[len(dye) + 1:]
            index = 1 if 'terracotta' in rest else 2 if 'glass' in rest else 0
            return DYES[dye][index], PANE if index == 2 else ROCK
    if 'brick' in name:
        return '7b7a7b', BRICK
    if name.endswith(('mushroom', 'allium', 'fern', 'grass', 'poppy')):
        return '6b8f45', ROCK
    return '85868a', ROCK


SIDES = {'north': (0, 0, 16, 8), 'south': (0, 8, 16, 16), 'west': (0, 0, 8, 16), 'east': (8, 0, 16, 16)}  # x0 z0 x1 z1
LEFT = {'north': 'west', 'west': 'south', 'south': 'east', 'east': 'north'}
OPPOSITE = {'north': 'south', 'south': 'north', 'west': 'east', 'east': 'west'}


def stairs(properties):
    facing, shape = properties.get('facing', 'north'), properties.get('shape', 'straight')
    front, back = SIDES[facing], SIDES[OPPOSITE[facing]]

    def both(a, b):
        return max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])

    side = SIDES[LEFT[facing] if shape.endswith('left') else OPPOSITE[LEFT[facing]]]
    steps = [front] if shape == 'straight' else [both(front, side)] if shape.startswith('outer') else [front, both(back, side)]
    top = properties.get('half', 'bottom') == 'top'
    boxes = [(0, 8, 0, 16, 16, 16) if top else (0, 0, 0, 16, 8, 16)]
    low, high = (0, 8) if top else (8, 16)
    return tuple(boxes + [(x0, low, z0, x1, high, z1) for x0, z0, x1, z1 in steps])


def arms(properties, half_width, post, rails):
    """Fences, walls and panes: a post and an arm to each connected side."""
    boxes = [post] if post else []
    a, b = 8 - half_width, 8 + half_width
    for side, box in (('north', (a, 0, b, 8)), ('south', (a, 8, b, 16)), ('west', (0, a, 8, b)), ('east', (8, a, 16, b))):
        if properties.get(side, 'none') not in ('none', 'false'):
            boxes.extend((box[0], low, box[1], box[2], high, box[3]) for low, high in rails)
    return tuple(boxes)


def against(facing, thickness, low=0, high=16, inset=0):
    """A thin box on the side of the cell opposite to [facing] (ladders, doors, buttons on a wall)."""
    return {
        'north': (inset, low, 16 - thickness, 16 - inset, high, 16), 'south': (inset, low, 0, 16 - inset, high, thickness),
        'west': (16 - thickness, low, inset, 16, high, 16 - inset), 'east': (0, low, inset, thickness, high, 16 - inset),
    }[facing]


def boxes_of(name, properties):
    """The visible boxes of a block state in sixteenths of a block."""
    facing = properties.get('facing', 'north')
    if name == 'snow':
        return ((0, 0, 0, 16, 2 * int(properties.get('layers', 1)), 16),)
    if name.endswith('_slab'):
        kind = properties.get('type', 'bottom')
        return FULL if kind == 'double' else ((0, 8, 0, 16, 16, 16),) if kind == 'top' else ((0, 0, 0, 16, 8, 16),)
    if name.endswith('_stairs'):
        return stairs(properties)
    if name.endswith('_carpet') or name in ('rail', 'redstone_wire'):
        return ((0, 0, 0, 16, 1, 16),)
    if name.endswith('_pressure_plate'):
        return ((1, 0, 1, 15, 1, 15),)
    if name.endswith('_fence'):
        return arms(properties, 1, (6, 0, 6, 10, 16, 10), ((6, 9), (12, 15)))
    if name.endswith('_wall'):
        return arms(properties, 3, (4, 0, 4, 12, 16, 12) if properties.get('up', 'true') == 'true' else None, ((0, 14),)) or ((4, 0, 4, 12, 16, 12),)
    if name.endswith('_pane') or name == 'iron_bars':
        return arms(properties, 1, (7, 0, 7, 9, 16, 9), ((0, 16),))
    if name == 'ladder':
        return (against(facing, 1),)
    if name.endswith('_door'):
        return (against(facing if properties.get('open', 'false') == 'false' else LEFT[facing], 3),)
    if name.endswith('_trapdoor'):
        if properties.get('open', 'false') == 'true':
            return (against(facing, 3),)
        return ((0, 13, 0, 16, 16, 16),) if properties.get('half') == 'top' else ((0, 0, 0, 16, 3, 16),)
    if name.endswith('_fence_gate'):
        return ((0, 5, 7, 16, 16, 9),) if facing in ('north', 'south') else ((7, 5, 0, 9, 16, 16),)
    if name == 'torch':
        return ((7, 0, 7, 9, 10, 9),)
    if name == 'wall_torch':
        return (against(facing, 4, 3, 13, 6),)
    if name.endswith('_button') or name in ('lever', 'tripwire_hook'):
        face = properties.get('face', 'wall')
        return ((5, 0, 6, 11, 2, 10),) if face == 'floor' else ((5, 14, 6, 11, 16, 10),) if face == 'ceiling' else (against(facing, 2, 6, 10, 5),)
    if name.endswith('_wall_sign'):
        return (against(facing, 2, 4, 12),)
    if name in ('chest', 'anvil'):
        return ((1, 0, 1, 15, 14, 15),)
    if name == 'player_head':
        return ((4, 0, 4, 12, 8, 12),)
    if name in ('hopper', 'cauldron'):
        return ((0, 4, 0, 16, 16, 16),)
    if name == 'fire':
        return ((3, 0, 3, 13, 11, 13),)
    if name in ('water', 'lava'):
        return ((0, 0, 0, 16, 14, 16),)
    if name == 'flower_pot' or name.endswith(('mushroom', 'allium', 'fern', 'short_grass', 'poppy')):
        return ((5, 0, 5, 11, 8, 11),)
    return FULL


class Terrain:
    """The Bobby region files around a path; blocks as indices into [states] (name, properties)."""

    HIDDEN, AIR = 0, 1

    def __init__(self, folder):
        self.folder = folder
        spec = importlib.util.spec_from_file_location('bobby_island_report', os.path.join(HERE, 'bobby-island-report.py'))
        self.report = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.report)
        self.files, self.chunks, self.decoded, self._full = set(), {}, {}, {}
        self.states = [('', {}), ('air', {})]
        self.index = {('air', ()): self.AIR}

    def state(self, name, properties=None):
        properties = properties or {}
        key = (name, tuple(sorted(properties.items())))
        if name in INVISIBLE:
            return self.AIR
        if key not in self.index:
            self.index[key] = len(self.states)
            self.states.append((name, properties))
        return self.index[key]

    def _chunk(self, cx, cz):
        file = (cx >> 5, cz >> 5)
        if file not in self.files:
            self.files.add(file)
            path = os.path.join(self.folder, f'r.{file[0]}.{file[1]}.mca')
            if os.path.exists(path):
                for x, z, nbt in self.report.chunks_of(path):
                    self.chunks[(x, z)] = {s.get('Y', 0): s for s in nbt.get('sections') or [] if isinstance(s, dict)}
        return self.chunks.get((cx, cz), {})

    def section(self, cx, cy, cz):
        """4096 state indices (y, z, x order) or None when nothing is cached there."""
        key = (cx, cy, cz)
        if key not in self.decoded:
            section = self._chunk(cx, cz).get(cy)
            values = None
            if section is not None:
                states = section.get('block_states') or {}
                palette = states.get('palette') or []
                # The report's decoder keeps names only: numbered palette names keep the block properties too.
                numbered = {'block_states': {'palette': [str(index) for index in range(len(palette))], 'data': states.get('data')}}
                names = self.report.decode_section(numbered)
                if names is not None:
                    known = [self._entry(entry) for entry in palette]
                    values = array('H', (known[int(name)] if name != '?' else self.AIR for name in names))
            self.decoded[key] = values
        return self.decoded[key]

    def _entry(self, entry):
        name = self.report.palette_name(entry).removeprefix('minecraft:')
        properties = {}
        if isinstance(entry, dict):
            properties = {str(key): str(value) for key, value in (entry.get('properties') or entry.get('Properties') or {}).items()
                          if key != 'waterlogged'}
        return self.state(name, properties)

    def at(self, x, y, z):
        """State index, HIDDEN where nothing is cached."""
        section = self.section(x >> 4, y >> 4, z >> 4)
        return section[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] if section is not None else self.HIDDEN

    def is_full(self, index):
        """A full opaque cube: hides what is behind it."""
        if index == self.HIDDEN:
            return True
        if index == self.AIR:
            return False
        if index not in self._full:
            name, properties = self.states[index]
            self._full[index] = kind_of(name) == SOLID and boxes_of(name, properties) == FULL
        return self._full[index]

    def ground(self, x, y, z):
        """The block the feet at (x, y, z) stand on: (name, properties) or None."""
        cell = (math.floor(x), math.floor(y + 1e-3), math.floor(z))
        for down in (0, 1):
            index = self.at(cell[0], cell[1] - down, cell[2])
            if index not in (self.HIDDEN, self.AIR):
                return self.states[index]
        return None


def kind_of(name):
    if name in GLOWING:
        return GLOW
    if name == 'water':
        return LIQUID
    return GLASS if 'glass' in name or name == 'ice' else SOLID


def change_state(terrain, x, y, z, block):
    """State index of a logged block id: the cached block's own state when it is the same block (it keeps its properties)."""
    match = re.match(r'(?:minecraft:)?(\w+)(?:\[(.*)\])?$', block)
    if match is None:
        return terrain.AIR
    base = terrain.at(x, y, z)
    if not match[2] and base != terrain.HIDDEN and terrain.states[base][0] == match[1]:
        return base
    properties = dict(pair.split('=', 1) for pair in (match[2] or '').split(',') if '=' in pair)
    return terrain.state(match[1], properties)


FAMILY_BLOCKS = {'glacite': 'packed_ice', 'umber': 'terracotta', 'tungsten': 'clay', 'mithril': 'prismarine', 'titanium': 'polished_diorite'}


def ore_block(family):
    if family.startswith('gemstone:'):
        return family.split(':', 1)[1] + '_stained_glass'
    return FAMILY_BLOCKS.get(family, 'packed_ice')


def leaves_a_hole(name):
    """Mined Glacite and gemstones are gone until they grow back; every other ore turns to bedrock (Hypixel)."""
    return name == 'packed_ice' or 'stained_glass' in name


def block_changes(run, terrain):
    """Logged block changes as (tick, x, y, z, state before, state after), in order, without repeats.

    The cached terrain may hold bedrock or a hole where somebody had just mined: a block the bot aims at or that changes
    during the run was ore at the start. Ore that grows back while the player is far away is not logged: it is back when
    the bot aims at it again. A block the bot dug goes even without a block line, and what it leaves follows from the ore:
    older sims logged bedrock for every ore.
    """
    AIMED, MINED = 'aimed', 'mined'
    bedrock = terrain.state('bedrock')
    gone = (bedrock, terrain.AIR)
    targets = [(tick, data['pos'], data['family']) for tick, kind, data in run.events if kind == 'target']
    dug = [(tick, data['pos'], data['family']) for tick, kind, data in run.events if kind == 'broken' and data['took'] is not None]
    lines = {}
    for tick, x, y, z, _ in run.blocks:
        lines.setdefault((x, y, z), []).append(tick)
    logged = [(tick, 0, (x, y, z), change_state(terrain, x, y, z, block)) for tick, x, y, z, block in run.blocks]
    logged += [(tick, 1, pos, MINED) for tick, pos, _ in dug if all(abs(tick - at) > TICKS_PER_SECOND for at in lines.get(pos, ()))]
    logged += [(tick, 2, pos, AIMED) for tick, pos, _ in targets]
    logged.sort(key=lambda entry: entry[:2])
    # What stands (or grows back) at each place: the cached block, else what the log says, else the ore the bot was after.
    ore = {pos: terrain.at(*pos) for _, _, pos, _ in logged}
    ore = {pos: state for pos, state in ore.items() if state not in (terrain.HIDDEN, *gone)}
    for _, _, pos, state in logged:
        if state not in (AIMED, MINED, *gone):
            ore.setdefault(pos, state)
    for _, pos, family in targets + dug:
        ore.setdefault(pos, terrain.state(ore_block(family)))

    now, changes = {}, []
    for tick, _, pos, after in logged:
        if pos not in now:
            now[pos] = cached = terrain.at(*pos)
            if pos not in ore:
                family = targets[max(0, bisect.bisect_right(targets, tick, key=lambda target: target[0]) - 1)][2] if targets else 'glacite'
                ore[pos] = terrain.state(ore_block(family))
            if cached in gone and after in (AIMED, MINED, *gone) and tick > run.start:
                now[pos] = ore[pos]
                changes.append((run.start, *pos, cached, now[pos]))
        standing = now[pos] not in gone
        if after in (AIMED, MINED) and standing == (after == AIMED):
            continue
        if after == AIMED:
            after = ore[pos]
        elif after in (MINED, bedrock):
            after = terrain.AIR if leaves_a_hole(terrain.states[now[pos] if standing else ore[pos]][0]) else bedrock
        if after != now[pos]:
            changes.append((tick, *pos, now[pos], after))
            now[pos] = after
    changes.sort(key=lambda change: change[0])
    return changes


def visible_blocks(run, terrain, changes, radius):
    """{(x, y, z): state} of open cells reachable from the path within the radius and of every block that borders them."""
    # Rows of the spheres around the path as bit masks over x.
    eyes = {(math.floor(entry[2]), math.floor(entry[3]), math.floor(entry[4])) for entry in run.cam}
    span = []
    for dy in range(-radius, radius + 1):
        for dz in range(-radius, radius + 1):
            rest = radius * radius - dy * dy - dz * dz
            if rest >= 0:
                half = math.isqrt(rest)
                span.append((dy, dz, half))
    low = min(eye[0] for eye in eyes) - radius - 1
    rows = {}
    for ex, ey, ez in eyes:
        for dy, dz, half in span:
            key = (ey + dy, ez + dz)
            rows[key] = rows.get(key, 0) | (((1 << (2 * half + 1)) - 1) << (ex - half - low))
    # A block that is gone at some time opens the view behind it.
    opened = {(x, y, z) for _, x, y, z, before, after in changes if not terrain.is_full(before) or not terrain.is_full(after)}
    found, queue = {}, []
    for x, y, z in eyes:
        for down in (0, 1):
            if (x, y - down, z) not in found and not terrain.is_full(terrain.at(x, y - down, z)):
                found[(x, y - down, z)] = terrain.at(x, y - down, z)
                queue.append((x, y - down, z))
    while queue:
        x, y, z = queue.pop()
        for cell in ((x + 1, y, z), (x - 1, y, z), (x, y + 1, z), (x, y - 1, z), (x, y, z + 1), (x, y, z - 1)):
            if cell in found or not (rows.get((cell[1], cell[2]), 0) >> max(0, cell[0] - low)) & 1:
                continue
            state = terrain.at(*cell)
            found[cell] = state
            if state != terrain.HIDDEN and (not terrain.is_full(state) or cell in opened):
                queue.append(cell)
    for _, x, y, z, before, _ in changes:
        if (x, y, z) in found:
            for cell in ((x + 1, y, z), (x - 1, y, z), (x, y + 1, z), (x, y - 1, z), (x, y, z + 1), (x, y, z - 1)):
                found.setdefault(cell, terrain.at(*cell))
    return found


def varint(out, value):
    while value >= 0x80:
        out.append(value & 0x7F | 0x80)
        value >>= 7
    out.append(value)


def pack_terrain(run, terrain, radius):
    """The page's terrain: palette, sections as run lengths of palette indices (0 hidden, 1 air), block changes."""
    changes = block_changes(run, terrain)
    cells = visible_blocks(run, terrain, changes, radius)
    used = {terrain.HIDDEN: 0, terrain.AIR: 1}

    def local(state):
        return used.setdefault(state, len(used))

    sections = {}
    for (x, y, z), state in cells.items():
        section = sections.setdefault((x >> 4, y >> 4, z >> 4), array('H', [0]) * 4096)
        section[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] = local(state)
    data, index = bytearray(), []
    for (sx, sy, sz), values in sorted(sections.items()):
        index.extend((sx, sy, sz))
        position = 0
        while position < 4096:
            until = position + 1
            while until < 4096 and values[until] == values[position]:
                until += 1
            varint(data, until - position)
            varint(data, values[position])
            position = until
    shown = [(tick - run.start, x, y, z, local(before), local(after)) for tick, x, y, z, before, after in changes if (x, y, z) in cells]
    palette = []
    for state in used:
        name, properties = terrain.states[state]
        if state in (terrain.HIDDEN, terrain.AIR):
            palette.append(None)
            continue
        paint, pattern = colour(name)
        boxes = boxes_of(name, properties)
        palette.append([block_name(name, properties), paint, kind_of(name), pattern, None if boxes == FULL else [list(box) for box in boxes]])
    solid = sum(1 for state in cells.values() if state not in (terrain.HIDDEN, terrain.AIR))
    return {'palette': palette, 'sections': index, 'cells': pack(data), 'changes': [value for change in shown for value in change]}, solid


# ── Page ─────────────────────────────────────────────────────────────

def pack(values):
    """Little-endian typed array (or bytes) as base64."""
    if isinstance(values, array) and sys.byteorder == 'big':
        values = array(values.typecode, values)
        values.byteswap()
    return base64.b64encode(bytes(values)).decode('ascii')


def run_lengths(category):
    out, since = [], 0
    for index in range(1, len(category) + 1):
        if index == len(category) or category[index] != category[since]:
            out.extend((since, index, CATEGORIES.index(category[since])))
            since = index
    return out


def page_run(story, values, label, terrain, radius):
    """Everything the page needs for one run."""
    run = story.run
    start = run.start
    data = {
        'label': label, 'module': run.module, 'mod': run.mod, 'speed': run.speed, 'start': start, 'ticks': run.ticks,
        'numbers': {key: value for key, value in values.items() if key not in ('shares', 'ticks')}, 'shares': values['shares'],
        'categories': run_lengths(story.category), 'stop': stop_text(run), 'stopCause': run.stop_cause,
        'events': [[tick - start, *rest] for tick, *rest in page_events(story)],
        'digs': [[dig.start - start, dig.end - start, *dig.pos, dig.expected or 0, dig.outcome, family_name(dig.family)] for dig in story.digs],
        'targets': [[tick - start, *data['pos'], *data['aim'], family_name(data['family'])] for tick, kind, data in run.events if kind == 'target'],
        'gaps': [
            {'start': begin - start, 'end': end - start, 'text': gap_text(story, begin, end),
             'parts': [story.category[begin - start:end - start].count(name) for name in CATEGORIES]}
            for begin, end in sorted(story.gaps, key=lambda gap: gap[0] - gap[1])[:GAP_LIST]
        ],
        'detours': [
            {'start': turn['broken'] - start, 'path': round(turn['path'], 1), 'direct': round(turn['direct'], 1), 'pause': turn['pause'],
             'why': ', '.join(name for name, on in (('Blick zur Seite', turn['glance']), ('Zögern', turn['hesitate']),
                                                    ('Überschwinger', turn['over'])) if on)}
            for turn in detours(story)[:DETOUR_LIST]
        ],
        'warps': [
            {'start': warp.start - start, 'kind': WARP_NAMES[warp.kind], 'ticks': warp.end - warp.start, 'outcome': warp.outcome,
             'text': WARP_OUTCOMES.get(warp.outcome, warp.outcome), 'detail': warp.detail, 'ground': warp.ground,
             'cell': list(warp.cell) if warp.cell else None}
            for warp in story.warps
        ],
    }
    if run.samples and terrain is not None:
        blocks, solid = pack_terrain(run, terrain, radius)
        samples = run.samples
        data['terrain'] = blocks
        data['blocks'] = solid
        data['cam'] = {
            'ticks': pack(array('i', (entry[0] - start for entry in run.cam))),
            'eyes': pack(array('i', (round(value * 1000) for entry in run.cam for value in entry[2:5]))),
            'flags': pack(bytes((entry[5] | entry[6] << 1) for entry in run.cam)),
            'keys': pack(bytes(entry[7] for entry in run.cam)),
            'at': pack(array('i', (round((sample[0] - start) * 1000) for sample in samples))),
            'yaw': pack(array('i', (round(sample[1] * 100) for sample in samples))),
            'pitch': pack(array('h', (round(sample[2] * 100) for sample in samples))),
        }
    return data


def build_page(runs, title):
    def part(name):
        with open(os.path.join(PAGE_DIR, name), encoding='utf-8') as handle:
            return handle.read()

    payload = {
        'runs': runs, 'categories': [[name, CATEGORY_LABELS[name], CATEGORY_NOTES[name]] for name in CATEGORIES],
        'metrics': [list(metric) for metric in METRICS], 'groups': GROUPS, 'ratings': RATINGS,
    }
    text = json.dumps(payload, ensure_ascii=False, separators=(',', ':')).replace('<', '\\u003c')
    page = part('page.html')
    for name, value in (('/*STYLE*/', part('replay.css')), ('/*SCRIPT*/', part('replay.js')), ('/*DATA*/', text), ('<!--TITLE-->', title)):
        page = page.replace(name, value)
    return page


# ── Command line ─────────────────────────────────────────────────────

def show(value, unit):
    if value is None:
        return '-'
    return {'n': '%d', 'n1': '%.1f', 'pct': '%.1f %%', 'deg': '%.1f deg', 'degs': '%.0f deg/s', 's': '%.2f s', 'blocks': '%.2f'}[unit] % value


def target_text(key):
    low, high = TARGETS.get(key, (None, None))
    return '' if low is None and high is None else f'<= {high}' if low is None else f'>= {low}' if high is None else f'{low} to {high}'


def print_stats(entries, hand=None):
    """The numbers of one or two runs as a table (beside a player's by hand), then the longest gaps, detours, warps and the stop."""
    columns = [(label, values) for label, _, values in entries] + ([('von Hand', hand)] if hand else [])
    print('  '.join(['metric'.ljust(18)] + [label.rjust(16) for label, _ in columns] + ['Mithril-Ziel'.rjust(12)]))
    for key, _, label, unit, _, _ in METRICS:
        print('  '.join([key.ljust(18)] + [show(values[key], unit).rjust(16) for _, values in columns] + [target_text(key).rjust(12), label]))
    for name in CATEGORIES:
        print('  '.join([f'share {name}'.ljust(18)] + [show(values['shares'][name], 'pct').rjust(16) for _, values in columns] + [' ' * 12, CATEGORY_LABELS[name]]))
    for label, story, values in entries:
        run = story.run
        print(f'\n== {label}: {run.module} {run.mod}, {values["minutes"]:.2f} min (t={run.start}..{run.end}), '
              f'{len(run.cam)} CAM lines, {len(run.samples)} camera samples, {len(run.blocks)} block changes')
        if not values['pick_exact']:
            print('Pickobulus blocks are the bot\'s own prediction (the log has no counted ones)')
        print(f'stop: {run.stop_reason or "none"}{f" ({run.stop_cause})" if run.stop_cause else ""}')
        print('longest gaps without a paying dig:')
        for start, end in sorted(story.gaps, key=lambda gap: gap[0] - gap[1])[:GAP_LIST]:
            print(f'  t={start:<6} {(end - start) / TICKS_PER_SECOND:6.2f} s  {gap_text(story, start, end)}')
        found = detours(story)
        if found:
            print(f'camera detours (at least {DETOUR_MIN_DEGREES:.0f} deg too far): {len(found)}')
            for turn in found[:DETOUR_LIST]:
                print(f'  t={turn["broken"]:<6} {turn["path"]:6.1f} deg turned, {turn["direct"]:.1f} direct, pause {turn["pause"]}t')
        if story.warps:
            print('warps:')
            for warp in story.warps:
                cell = ','.join(map(str, warp.cell)) if warp.cell else ''
                print(f'  t={warp.start:<6} {warp.kind:<12} {cell:<14} {warp.end - warp.start:>3}t {warp.outcome:<9} {warp.ground} {warp.detail}')


def load(path, number, terrain):
    runs = parse(path)
    if not runs:
        sys.exit(f'{path}: no miner run ([AMDBG ...] START) in this log')
    if number is not None and not 1 <= number <= len(runs):
        sys.exit(f'{path}: has {len(runs)} run(s), no run {number}')
    run = runs[number - 1] if number is not None else max(runs, key=lambda entry: entry.ticks)
    if len(runs) > 1:
        print(f'{path}: {len(runs)} runs, showing run {runs.index(run) + 1} ({run.ticks / TICKS_PER_MINUTE:.1f} min)', file=sys.stderr)
    story = Story(run)
    if terrain is not None:
        for warp in story.warps:
            ground = terrain.ground(*warp.feet) if warp.feet else None
            if ground is None and warp.cell and warp.kind != 'camp':
                ground = terrain.ground(warp.cell[0] + 0.5, warp.cell[1], warp.cell[2] + 0.5)
            warp.ground = block_name(*ground) if ground else ''
    return story


def main():
    sys.dont_write_bytecode = True
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('log')
    parser.add_argument('--compare', metavar='LOG2', help='an older run to compare with (Vorher)')
    parser.add_argument('--terrain', metavar='DIR', help='Bobby region folder (r.X.Z.mca)')
    parser.add_argument('--out', default='replay.html')
    parser.add_argument('--label', help='name of the run on the page')
    parser.add_argument('--compare-label', help='name of the run given with --compare')
    parser.add_argument('--title', default='Mining-Bot Replay', help='page title, two to four words')
    parser.add_argument('--run', type=int, help='which run of the log (1 = first); default: the longest')
    parser.add_argument('--radius', type=int, default=24, help='blocks around the path to embed')
    parser.add_argument('--hand', metavar='CSV', help='a player mining by hand, 30 pictures a second, as a column beside the numbers')
    parser.add_argument('--stats-only', action='store_true', help='print the numbers, write no page')
    args = parser.parse_args()

    terrain = Terrain(args.terrain) if args.terrain else None
    entries = []
    if args.compare:
        story = load(args.compare, None, terrain)
        entries.append((args.compare_label or 'Vorher', story, numbers(story)))
    story = load(args.log, args.run, terrain)
    entries.append((args.label or ('Nachher' if args.compare else 'Lauf'), story, numbers(story)))
    print_stats(entries, hand_numbers(args.hand) if args.hand else None)
    if args.stats_only:
        return
    runs = [page_run(story, values, label, terrain, args.radius) for label, story, values in entries]
    for (label, story, _), run in zip(entries, runs):
        if 'cam' not in run:
            why = 'the log has no CAM lines' if not story.run.samples else 'no --terrain given'
            print(f'{label}: numbers only, no player ({why})', file=sys.stderr)
        else:
            print(f'{label}: {run["blocks"]} blocks, {len(run["terrain"]["cells"]) / 1e6:.2f} MB terrain, '
                  f'{sum(map(len, run["cam"].values())) / 1e6:.2f} MB camera', file=sys.stderr)
    page = build_page(runs, args.title)
    with open(args.out, 'w', encoding='utf-8') as handle:
        handle.write(page)
    print(f'wrote {args.out} ({os.path.getsize(args.out) / 1e6:.1f} MB)', file=sys.stderr)


if __name__ == '__main__':
    sys.exit(main())
