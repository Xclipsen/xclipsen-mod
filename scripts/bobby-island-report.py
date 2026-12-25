#!/usr/bin/env python3
"""Tells which Hypixel island each Bobby world cache folder holds, and merges them into one folder per island.

Without options it reads the given folders as mining islands (see below). For all SkyBlock islands:

    python3 -I scripts/bobby-island-report.py --islands ROOT...              # folder -> island table, read-only
    python3 -I scripts/bobby-island-report.py --merge=data/islands ROOT...   # also writes data/islands/<island>/ and README.md

ROOT is searched for region files at any depth. Both can be run again at any time: new folders only have to lie under a ROOT, unchanged
region files come from the cache file (`<merge folder>/.index.json`). How the islands are told apart and which copy of a chunk wins:
"All islands" below and docs/testing.md.

Mining islands:


Counts the blocks that mark the mining islands in every folder (region files `r.X.Z.mca` directly inside), compares
the folders block by block where they overlap (two lobbies of one island are nearly identical there) and prints a
folder -> island table, then the Mithril areas of the Dwarven Mines folders. Run it with `python3 -I`, since the region
files are untrusted input:

    python3 -I scripts/bobby-island-report.py data/bobby-hypixel/*
    python3 -I scripts/bobby-island-report.py --mithril-map data/bobby-hypixel/679   # plus a chunk map of the ores

Rules (block coordinates):
- Dwarven Mines: the Dwarven Village floor at (37, 201, -123) with air above, or many Mithril blocks (gray/light blue
  wool, cyan terracotta, prismarine variants) with Titanium (polished diorite) inside x -260..260, z -260..260.
- Glacite Tunnels: the Dwarven Mines south of the Base Camp (z > 160) with Glacite hard stone (infested stone),
  packed ice (Glacite), clay and infested cobblestone (Tungsten), brown terracotta (Umber) and stained glass.
- Crystal Hollows: every chunk inside x/z 202..823.
- Glacite Mineshaft: a small instance (under 150 chunks) of Glacite hard stone without the Dwarven Village.
26.x palettes store a block as a string or as a compound with `""` or `id` (+ `properties`). See docs/testing.md.
"""
import argparse
import collections
import gzip
import hashlib
import importlib.util
import json
import multiprocessing
import os
import random
import struct
import sys
import time
import zlib

SECTOR = 4096
MITHRIL_TIER = {'minecraft:gray_wool': 'gray', 'minecraft:cyan_terracotta': 'gray', 'minecraft:prismarine': 'prismarine',
                'minecraft:prismarine_bricks': 'prismarine', 'minecraft:dark_prismarine': 'prismarine',
                'minecraft:light_blue_wool': 'light_blue'}
TITANIUM = 'minecraft:polished_diorite'
HARD_STONE_GLACITE = 'minecraft:infested_stone'
GLACITE_ORES = {'minecraft:packed_ice': 'glacite', 'minecraft:clay': 'tungsten', 'minecraft:infested_cobblestone': 'tungsten',
                'minecraft:brown_terracotta': 'umber', 'minecraft:terracotta': 'umber', 'minecraft:smooth_red_sandstone': 'umber'}
HOLLOWS = (202, 823)
DWARVEN_BOX = (-260, 260, -260, 260)
VILLAGE_FLOOR = (37, 201, -123)
BASE_CAMP_Z = 160
AIR = ('minecraft:air', 'minecraft:cave_air', 'minecraft:void_air')


def read_nbt(buf):
    """Parses one named root compound (region chunk NBT) into Python values; arrays stay bytes/tuples."""
    pos = 0

    def take(fmt):
        nonlocal pos
        value = struct.unpack_from('>' + fmt, buf, pos)[0]
        pos += struct.calcsize('>' + fmt)
        return value

    def text():
        nonlocal pos
        size = take('H')
        pos += size
        return buf[pos - size:pos].decode('utf-8', 'replace')

    def payload(tag):
        nonlocal pos
        if tag in (1, 2, 3, 4, 5, 6):
            return take('bhiqfd'[tag - 1])
        if tag == 7:
            size = take('i')
            pos += size
            return buf[pos - size:pos]
        if tag == 8:
            return text()
        if tag == 9:
            element = take('b')
            return [payload(element) for _ in range(take('i'))]
        if tag == 10:
            values = {}
            while True:
                child = take('b')
                if child == 0:
                    return values
                name = text()
                values[name] = payload(child)
        if tag in (11, 12):
            size = take('i')
            width = 4 if tag == 11 else 8
            pos += width * size
            return struct.unpack_from('>%d%s' % (size, 'i' if tag == 11 else 'q'), buf, pos - width * size)
        raise ValueError('unknown NBT tag %d' % tag)

    if take('b') != 10:
        raise ValueError('chunk NBT does not start with a compound')
    text()
    return payload(10)


def palette_name(entry):
    if isinstance(entry, str):
        return entry
    if isinstance(entry, dict):
        name = entry.get('id', entry.get('', entry.get('Name', '?')))
        return name if isinstance(name, str) else '?'
    return '?'


def chunks_of(path):
    """Yields (chunk x, chunk z, chunk NBT) for every readable chunk of one region file."""
    with open(path, 'rb') as handle:
        data = handle.read()
    if len(data) < 2 * SECTOR:
        return
    for index in range(1024):
        location = int.from_bytes(data[4 * index:4 * index + 3], 'big')
        if location == 0 or data[4 * index + 3] == 0:
            continue
        start = location * SECTOR
        if start + 5 > len(data):
            continue
        length = struct.unpack_from('>i', data, start)[0]
        if length <= 1 or start + 4 + length > len(data):
            continue
        compression = data[start + 4]
        raw = data[start + 5:start + 4 + length]
        try:
            body = {1: gzip.decompress, 2: zlib.decompress, 3: bytes}.get(compression, lambda _: None)(raw)
            if body is None:
                continue
            nbt = read_nbt(body)
        except (ValueError, zlib.error, OSError, struct.error, EOFError):
            continue
        x, z = nbt.get('xPos'), nbt.get('zPos')
        if isinstance(x, int) and isinstance(z, int):
            yield x, z, nbt


def decode_section(section):
    """The 4096 block names of a section (index y*256 + z*16 + x), or None for an empty palette."""
    states = section.get('block_states') or {}
    palette = [palette_name(entry) for entry in states.get('palette') or []]
    if not palette:
        return None
    longs = states.get('data')
    if not longs or len(palette) == 1:
        return [palette[0]] * 4096
    bits = max(4, (len(palette) - 1).bit_length())
    per_long = 64 // bits
    mask = (1 << bits) - 1
    names = []
    for value in longs:
        value &= 0xFFFFFFFFFFFFFFFF
        for _ in range(per_long):
            if len(names) == 4096:
                break
            index = value & mask
            names.append(palette[index] if index < len(palette) else '?')
            value >>= bits
    names.extend(['?'] * (4096 - len(names)))
    return names


class Folder:
    def __init__(self, path):
        self.path = path
        self.name = os.path.basename(os.path.normpath(path))
        self.sections = {}  # (cx, cz) -> {section y: section NBT}, decoded lazily
        self.blocks = {}
        self.bounds = None
        self.solid_y = None
        self.ore_chunks = {}  # (cx, cz) -> [gray, prismarine, light blue, titanium, min y, max y]
        self.glacite_south = 0

    def scan(self):
        for name in sorted(os.listdir(self.path)):
            parts = name.split('.')
            if len(parts) != 4 or parts[0] != 'r' or parts[3] != 'mca':
                continue
            for cx, cz, nbt in chunks_of(os.path.join(self.path, name)):
                self.sections[(cx, cz)] = {s.get('Y', 0): s for s in nbt.get('sections') or [] if isinstance(s, dict)}
        for (cx, cz), sections in self.sections.items():
            b = self.bounds
            self.bounds = (cx, cx, cz, cz) if b is None else (min(b[0], cx), max(b[1], cx), min(b[2], cz), max(b[3], cz))
            for sy, section in sections.items():
                names = decode_section(section)
                if names is None:
                    continue
                counts = {}
                for block in names:
                    counts[block] = counts.get(block, 0) + 1
                for block, count in counts.items():
                    self.blocks[block] = self.blocks.get(block, 0) + count
                    if block not in AIR:
                        y = sy * 16
                        self.solid_y = (y, y + 15) if self.solid_y is None else (min(self.solid_y[0], y), max(self.solid_y[1], y + 15))
                    if cz * 16 > BASE_CAMP_Z and (block in GLACITE_ORES or block == HARD_STONE_GLACITE):
                        self.glacite_south += count
                ores = [counts.get(b, 0) for b in MITHRIL_TIER if MITHRIL_TIER[b] == 'gray'], \
                    [counts.get(b, 0) for b in MITHRIL_TIER if MITHRIL_TIER[b] == 'prismarine'], \
                    counts.get('minecraft:light_blue_wool', 0), counts.get(TITANIUM, 0)
                total = sum(ores[0]) + sum(ores[1]) + ores[2] + ores[3]
                if total:
                    entry = self.ore_chunks.setdefault((cx, cz), [0, 0, 0, 0, 1 << 20, -(1 << 20)])
                    entry[0] += sum(ores[0])
                    entry[1] += sum(ores[1])
                    entry[2] += ores[2]
                    entry[3] += ores[3]
                    entry[4] = min(entry[4], sy * 16)
                    entry[5] = max(entry[5], sy * 16 + 15)

    def block_at(self, x, y, z):
        section = self.sections.get((x >> 4, z >> 4), {}).get(y >> 4)
        names = decode_section(section) if section else None
        return names[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] if names else None

    def count(self, names):
        return sum(self.blocks.get(name, 0) for name in names)

    def solid_chunks(self):
        return sum(1 for key in self.sections if any(
            any(palette_name(e) not in AIR for e in (s.get('block_states') or {}).get('palette') or [])
            for s in self.sections[key].values()))

    def has_village(self):
        floor = self.block_at(*VILLAGE_FLOOR)
        x, y, z = VILLAGE_FLOOR
        return floor is not None and floor not in AIR and self.block_at(x, y + 1, z) in AIR and self.block_at(x, y + 2, z) in AIR

    def island(self):
        if not self.solid_chunks():
            return 'empty'
        min_x, max_x, min_z, max_z = self.bounds[0] * 16, self.bounds[1] * 16 + 15, self.bounds[2] * 16, self.bounds[3] * 16 + 15
        if HOLLOWS[0] <= min_x and max_x <= HOLLOWS[1] and HOLLOWS[0] <= min_z and max_z <= HOLLOWS[1]:
            return 'Crystal Hollows'
        mithril = self.count(MITHRIL_TIER)
        inside_dwarven = DWARVEN_BOX[0] <= min_x and max_x <= DWARVEN_BOX[1] + 300 and DWARVEN_BOX[2] <= min_z
        village = self.has_village()
        hard_stone = self.blocks.get(HARD_STONE_GLACITE, 0)
        if village or (inside_dwarven and mithril > 5000 and self.blocks.get(TITANIUM, 0) > 50):
            return 'Dwarven Mines' + (' + Glacite Tunnels' if self.glacite_south > 10000 else '')
        if hard_stone > 10000 and len(self.sections) < 150:
            return 'Glacite Mineshaft'
        return 'not a mining island'


def same_map(a, b, rng):
    """Share of non-air sampled blocks that are equal where two folders overlap, or None without overlap."""
    common = sorted(set(a.sections) & set(b.sections))
    if not common:
        return None, 0
    same = differ = 0
    for key in rng.sample(common, min(40, len(common))):
        for sy in set(a.sections[key]) & set(b.sections[key]):
            names_a = decode_section(a.sections[key][sy])
            names_b = decode_section(b.sections[key][sy])
            if names_a is None or names_b is None:
                continue
            for index in range(0, 4096, 7):
                if names_a[index] in AIR and names_b[index] in AIR:
                    continue
                if names_a[index] == names_b[index]:
                    same += 1
                else:
                    differ += 1
    return (same / (same + differ) if same + differ else None), len(common)


# --- All islands ---
#
# The outer SkyBlock islands share one coordinate system, so Bobby puts them into the same numbered folders and only the place tells them
# apart (`shared`). The others have their own system around 0,0 and folders of their own (`own`), and islands that differ from lobby to
# lobby or player to player can't be merged: there the fullest folder is copied (`lobby`).
#
# An island is recognised by its known floors (scripts/bobby-island-floors.txt): a place where players stand, spread over the island.
# Old versions of an island and foreign terrain at the same place fail that test.
#
# Newest chunk wins, with one exception. The server also shows neighbour islands, but cuts them off along a straight line (Galatea's
# lobbies end the End at z -276 and Torrhus Canyon at z 212) and sends the chunks behind it empty. So a visit (chunks of one folder saved
# without a pause of ten minutes) that misses more than VIEW_LOSS of an island counts as such a view: its empty and cut chunks are ignored.

VISIT_PAUSE = 600
VIEW_LOSS = 0.2
FLOORS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'bobby-island-floors.txt')
MARKS = ('bedrock', 'stone_bricks', 'nether_bricks', 'infested_stone')  # tell the lobby islands apart
OVERWORLD, NETHER, END = 'overworld', 'the_nether', 'the_end'

# key = folder name, also the name of the island's list in xclipsen_testmod_trips: (title, kind, dimensions, block boxes minX, maxX, minZ, maxZ).
# The first box that holds a chunk of a shared folder wins.
ISLANDS = {
    'the_park': ('The Park', 'shared', (OVERWORLD,), ((-512, -257, -144, -1), (-512, -289, 0, 111))),
    'galatea': ('Galatea', 'shared', (OVERWORLD,), ((-1040, -513, -128, 111),)),
    'torrhus_canyon': ('Torrhus Canyon', 'shared', (OVERWORLD,), ((-1040, -480, 112, 335),)),
    'the_end': ('The End', 'shared', (OVERWORLD,), ((-816, -433, -432, -129),)),
    'spiders_den': ("Spider's Den", 'shared', (OVERWORLD, NETHER), ((-432, -129, -400, -209), (-432, -209, -208, -129))),
    'golemforge': ('Golemforge (Gold Mine)', 'shared', (OVERWORLD,), ((-128, 79, -368, -225),)),
    'deep_caverns': ('Deep Caverns', 'shared', (OVERWORLD,), ((-128, 79, -640, -369),)),
    'farming_islands': ('The Farming Islands', 'shared', (OVERWORLD,), ((80, 431, -672, -193),)),
    'hub': ('Hub', 'shared', (OVERWORLD,), ((-288, 271, -208, 239),)),
    'crimson': ('Crimson Isle', 'shared', (NETHER, OVERWORLD), ((-784, 79, -1136, -401),)),
    'dwarven_mines': ('Dwarven Mines + Glacite Tunnels', 'own', (OVERWORLD,), ((-272, 303, -256, 575),)),
    'critter_safari': ('Critter Safari', 'own', (OVERWORLD,), ((-304, 175, -240, 223),)),
    'jerrys_workshop': ("Jerry's Workshop", 'own', (OVERWORLD,), ((-240, 239, -224, 239),)),
    'rift': ('The Rift', 'own', (END,), ((-400, 399, -400, 399),)),
    'dungeon_hub': ('Dungeon Hub', 'own', (OVERWORLD,), ((-256, 143, -208, 239),)),
    'lotus_atoll': ('Lotus Atoll', 'own', (OVERWORLD,), ((-240, 303, -272, 239),)),
    'backwater_bayou': ('Backwater Bayou', 'own', (OVERWORLD,), ((-256, 303, -256, 255),)),
    'main_lobby': ('Hypixel main lobby', 'own', (OVERWORLD,), ((-336, 335, -336, 335),)),
    'crystal_hollows': ('Crystal Hollows', 'lobby', (OVERWORLD,), ((202, 823, 202, 823),)),
    'garden': ('Garden', 'lobby', (OVERWORLD,), ((-240, 239, -240, 239),)),
    'catacombs': ('Catacombs', 'lobby', (OVERWORLD,), ((-208, 239, -208, 239),)),
    'kuudra': ('Kuudra', 'lobby', (OVERWORLD,), ((-208, 239, -208, 239),)),
    'mineshaft': ('Glacite Mineshaft', 'lobby', (OVERWORLD,), ((-512, 511, -512, 511),)),
}
PASSABLE = {'light', 'vine', 'ladder', 'water', 'short_grass', 'tall_grass', 'fern', 'large_fern', 'torch', 'wall_torch', 'snow', 'rail', 'tripwire',
            'lever', 'seagrass', 'leaf_litter', 'firefly_bush', 'bush', 'dead_bush', 'cobweb', 'glow_lichen', 'sugar_cane', 'wheat', 'carrots',
            'potatoes', 'nether_wart', 'crimson_roots', 'warped_roots', 'nether_sprouts', 'hanging_roots', 'cave_vines', 'bubble_column', 'poppy'}
PASSABLE_ENDS = ('_carpet', '_button', '_sign', '_banner', '_sapling', '_pressure_plate', '_tulip', '_flower', '_orchid', 'daisy', 'bluet', 'petals',
                 '_mushroom', '_plant', '_fan', '_rail')


def passable(name):
    name = name.replace('minecraft:', '')
    return 'minecraft:' + name in AIR or name in PASSABLE or name.endswith(PASSABLE_ENDS)


def island_floors():
    """{(cx, cz): [(island, x, y, z)]} and {island: number of floors} from the floors file (`island x,y,z x,y,z ...`, `#` comments)."""
    by_chunk, total = {}, collections.Counter()
    with open(FLOORS_FILE, encoding='utf-8') as handle:
        for line in handle:
            words = line.split('#')[0].split()
            for word in words[1:]:
                x, y, z = (int(v) for v in word.split(','))
                by_chunk.setdefault((x >> 4, z >> 4), []).append((words[0], x, y, z))
                total[words[0]] += 1
    return by_chunk, total


def section_indices(section):
    """(palette names, 4096 palette indices as bytes or None if all are 0) of a section, or None without blocks."""
    states = section.get('block_states') or {}
    palette = [palette_name(entry) for entry in states.get('palette') or []]
    longs = states.get('data')
    if not palette or not longs or len(palette) == 1:
        return (palette, None) if palette else None
    bits = max(4, (len(palette) - 1).bit_length())
    mask = (1 << bits) - 1
    shifts = range(0, 64 // bits * bits, bits)
    indices = [(value >> shift) & mask for value in longs for shift in shifts][:4096]
    return palette, [min(i, len(palette) - 1) for i in indices] + [0] * (4096 - len(indices))


def chunk_facts(payload, floors):
    """What the islands need of one chunk: [x, z, data version, solid blocks, filled columns (hex, bit z*16+x), min y, max y, counts of MARKS,
    {island: [good floors, known floors]}]."""
    body = {1: gzip.decompress, 2: zlib.decompress, 3: bytes}[payload[4]](payload[5:])
    nbt = read_nbt(body)
    cx, cz = nbt['xPos'], nbt['zPos']
    solid, columns, low, high, marks, sections = 0, 0, None, None, collections.Counter(), {}
    for section in nbt.get('sections') or []:
        read = section_indices(section) if isinstance(section, dict) else None
        if read is None:
            continue
        palette, indices = read
        base = section.get('Y', 0) * 16
        sections[base >> 4] = read
        full = bytes(0 if name in AIR else 1 for name in palette)
        if 1 not in full:
            continue
        if indices is None:
            solid += 4096
            columns = int.from_bytes(b'\1' * 256, 'little')
            bottom, top = base, base + 15
            if palette[0].replace('minecraft:', '') in MARKS:
                marks[palette[0].replace('minecraft:', '')] += 4096
        else:
            cells = bytes(full[i] for i in indices)
            solid += cells.count(1)
            layers = [y for y in range(16) if 1 in cells[256 * y:256 * y + 256]]
            if not layers:
                continue
            for y in layers:
                columns |= int.from_bytes(cells[256 * y:256 * y + 256], 'little')
            bottom, top = base + layers[0], base + layers[-1]
            for i, name in enumerate(palette):
                if name.replace('minecraft:', '') in MARKS:
                    marks[name.replace('minecraft:', '')] += indices.count(i)
        low = bottom if low is None else min(low, bottom)
        high = top if high is None else max(high, top)

    def soft(x, y, z):
        read = sections.get(y >> 4)
        return read is None or passable(read[0][read[1][(y & 15) << 8 | (z & 15) << 4 | (x & 15)] if read[1] else 0])

    found = {}
    for island, x, y, z in floors.get((cx, cz), ()):
        good = any(soft(x, y + d, z) and soft(x, y + d + 1, z) and not soft(x, y + d - 1, z) for d in (0, 1, -1))
        entry = found.setdefault(island, [0, 0])
        entry[0] += good
        entry[1] += 1
    mask = sum(1 << i for i, v in enumerate(columns.to_bytes(256, 'little')) if v)
    return [cx, cz, nbt.get('DataVersion'), solid, '%x' % mask, low, high, dict(marks), found]


def merge_tool():
    """scripts/merge-bobby-regions.py: reads and writes whole chunks without touching them."""
    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'merge-bobby-regions.py')
    spec = importlib.util.spec_from_file_location('merge_bobby_regions', path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def index_region(job):
    """(path, mark, [[slot, timestamp, hash]], {hash: facts}) of one region file."""
    path, mark = job
    slots, facts = [], {}
    floors = island_floors()[0]
    for slot, (stamp, payload) in merge_tool().read_region(path).items():
        key = hashlib.blake2b(payload, digest_size=10).hexdigest()
        slots.append([slot, stamp, key])
        if key not in facts:
            try:
                facts[key] = chunk_facts(payload, floors)
            except (ValueError, KeyError, TypeError, IndexError, zlib.error, OSError, struct.error, EOFError):
                facts[key] = None
    return path, mark, slots, facts


def index_roots(roots, cache_path, jobs):
    """{folder: {(cx, cz): (timestamp, facts, path of the region file)}} for all region folders below the roots."""
    with open(FLOORS_FILE, 'rb') as handle:
        version = hashlib.blake2b(handle.read() + b'1', digest_size=10).hexdigest()
    cache = {'version': version, 'files': {}, 'chunks': {}}
    if cache_path and os.path.exists(cache_path):
        with open(cache_path, encoding='utf-8') as handle:
            stored = json.load(handle)
        if stored.get('version') == version:
            cache = stored
    files = []
    for root in roots:
        for directory, _, names in os.walk(root):
            files += [os.path.join(directory, n) for n in names if len(n.split('.')) == 4 and n.startswith('r.') and n.endswith('.mca')]
    todo = []
    for path in files:
        stat = os.stat(path)
        mark = [int(stat.st_mtime), stat.st_size]
        if cache['files'].get(path, [None])[0] != mark:
            todo.append((path, mark))
    print('%d region files, %d new or changed' % (len(files), len(todo)), file=sys.stderr, flush=True)
    if todo:
        with multiprocessing.Pool(jobs) as pool:
            for path, mark, slots, facts in pool.imap_unordered(index_region, todo):
                cache['files'][path] = [mark, slots]
                cache['chunks'].update(facts)
        if cache_path:
            with open(cache_path + '.tmp', 'w', encoding='utf-8') as handle:
                json.dump(cache, handle, separators=(',', ':'))
            os.replace(cache_path + '.tmp', cache_path)
    folders = {}
    for path in files:
        chunks = folders.setdefault(os.path.dirname(path), {})
        for _, stamp, key in cache['files'][path][1]:
            facts = cache['chunks'][key]
            if facts:
                chunks[(facts[0], facts[1])] = (stamp, facts, path)
    return folders


def dimension(folder):
    parts = os.path.normpath(folder).split(os.sep)
    return next((d for d in (NETHER, END) if d in parts), OVERWORLD)


def island_at(cx, cz, dim):
    """The shared island at a chunk. Crimson Isle's own dimension comes before the overworld islands it overlaps with."""
    names = [k for k, v in ISLANDS.items() if v[1] == 'shared' and dim in v[2]]
    for key in sorted(names, key=lambda k: ISLANDS[k][2][0] != dim):
        if any(b[0] <= cx * 16 <= b[1] and b[2] <= cz * 16 <= b[3] for b in ISLANDS[key][3]):
            return key
    return None


def lobby_island(chunks):
    """The island of a folder that differs between lobbies or players, from its size and typical blocks."""
    solid = {k: f for k, (_, f, _) in chunks.items() if f[3]}
    if not solid:
        return None
    x1, x2 = min(k[0] for k in solid) * 16, max(k[0] for k in solid) * 16 + 15
    z1, z2 = min(k[1] for k in solid) * 16, max(k[1] for k in solid) * 16 + 15
    marks = collections.Counter()
    for facts in solid.values():
        marks.update(facts[7])
    low = min(f[5] for f in solid.values())
    if min(x1, z1) >= HOLLOWS[0] - 15 and max(x2, z2) <= HOLLOWS[1] + 15 and len(solid) > 50:
        return 'crystal_hollows'
    if low == 66 and marks['bedrock'] >= 256 * len(solid):
        return 'garden'
    if marks['infested_stone'] > 10000 and len(chunks) < 150:
        return 'mineshaft'
    if x1 >= -208 and z1 >= -208 and x2 < 240 and z2 < 240:
        if marks['nether_bricks'] > 5000 and marks['bedrock'] > 5000:
            return 'kuudra'
        if marks['bedrock'] > 10000 and marks['stone_bricks'] > 10000:
            return 'catacombs'
    return None


def islands_of(chunks, folder):
    """{island: {(cx, cz): (timestamp, facts, path)}} of one folder, only islands that pass the floor test."""
    dim = dimension(folder)
    number = os.path.basename(os.path.normpath(folder))
    parts = {}
    for key, chunk in chunks.items():
        island = island_at(*key, dim)
        if island:
            parts.setdefault(island, {})[key] = chunk
    for island, (_, kind, dims, boxes) in ISLANDS.items():
        if kind == 'own' and dim in dims and number.isdigit():
            parts[island] = {k: c for k, c in chunks.items() if any(b[0] <= k[0] * 16 <= b[1] and b[2] <= k[1] * 16 <= b[3] for b in boxes)}
    score = {}
    for island, part in parts.items():
        good = known = 0
        for _, facts, _ in part.values():
            if facts[3] and island in facts[8]:
                good += facts[8][island][0]
                known += facts[8][island][1]
        if good >= 3 and good >= 0.6 * known:
            score[island] = good
    own = [i for i in score if ISLANDS[i][1] == 'own']
    if own:  # a folder of one island: the best match, foreign floors only fit by chance
        best = max(own, key=score.get)
        if score[best] > sum(n for i, n in score.items() if i not in own):
            score = {best: score[best]}
        else:
            score = {i: n for i, n in score.items() if i not in own}
    if not score and number.isdigit():
        lobby = lobby_island(chunks)
        return {lobby: chunks} if lobby else {}
    return {island: parts[island] for island in score}


AXES = ((0xFFFF, 16), (sum(1 << 16 * i for i in range(16)), 1))  # bits of one row and the step to the next: rows along x (axis z), along z (axis x)


def beyond(columns, axis, kept):
    """The columns of a chunk behind the rows `kept` of an axis (0: z, 1: x)."""
    line, step = AXES[axis]
    return columns & ~sum(line << step * i for i in kept)


def cut_line(facts, other):
    """(axis, kept rows) if this copy ends at a straight line, `other` goes on behind it and both have the same columns before it."""
    mine, theirs = int(facts[4], 16), int(other[4], 16)
    for axis, (line, step) in enumerate(AXES):
        rows = [i for i in range(16) if mine & line << step * i]
        if not rows or len(rows) == 16 or not (rows[0] == 0 or rows[-1] == 15):
            continue
        behind = beyond(theirs, axis, range(rows[0], rows[-1] + 1))
        both, before = bin(mine & theirs).count('1'), bin(theirs & ~behind).count('1')
        if behind and both >= 0.9 * max(before, bin(mine).count('1')):
            return axis, (rows[0], rows[-1])
    return None


def choose(copies):
    """{(cx, cz): [(timestamp, facts, path, folder)]} -> {(cx, cz): the copy to keep}."""
    visits, by_folder = {}, {}
    for key, options in copies.items():
        for option in options:
            by_folder.setdefault(option[3], []).append((option[0], key))
    for folder, saved in by_folder.items():
        last = number = 0
        for stamp, key in sorted(saved):
            number += stamp - last > VISIT_PAUSE
            last = stamp
            visits[(folder, key)] = (folder, number)
    # Lines where a visit's view ends: found on the chunks that are clearly cut, then used for all chunks on the same line.
    pairs = [(key, option, [o for o in options if o is not option and o[1][3]]) for key, options in copies.items() for option in options]
    lines = collections.Counter()
    for key, option, others in pairs:
        for found in {cut_line(option[1], other[1]) for other in others if option[1][3]} - {None}:
            lines[(visits[(option[3], key)], found[0], key[1 - found[0]], found[1])] += 1
    cut, seen, lost = set(), collections.Counter(), collections.Counter()
    for key, option, others in pairs:
        if not others:
            continue
        visit, mine = visits[(option[3], key)], int(option[1][4], 16)
        seen[visit] += 1
        for (_, axis, at, kept), count in ((k, n) for k, n in lines.items() if k[0] == visit) if mine else ():
            rows = range(kept[0], kept[1] + 1)
            if count > 1 and at == key[1 - axis] and not beyond(mine, axis, rows) and any(beyond(int(o[1][4], 16), axis, rows) for o in others):
                cut.add((option[3], key))
        lost[visit] += not mine or (option[3], key) in cut
    result = {}
    for key, options in copies.items():
        def rank(option):
            visit = visits[(option[3], key)]
            hurt = (option[3], key) in cut or (not option[1][3] and lost[visit] > VIEW_LOSS * seen[visit])
            numbered = os.path.basename(option[3]).isdigit()  # unnumbered folders mix all islands of a server
            return numbered and not hurt, option[1][3] > 0 or (numbered and not hurt), not hurt, option[0]
        result[key] = max(options, key=rank)
    return result


def write_island(out, chunks):
    """Writes the chosen chunks as region files, byte for byte; old region files of the island go away."""
    tool = merge_tool()
    os.makedirs(out, exist_ok=True)
    wanted = {}
    for (cx, cz), option in chunks.items():
        wanted.setdefault(option[2], []).append(((cz & 31) * 32 + (cx & 31), cx >> 5, cz >> 5))
    regions = {}
    for path, slots in wanted.items():
        read = tool.read_region(path)
        for slot, rx, rz in slots:
            regions.setdefault((rx, rz), {})[slot] = read[slot]
    names = {'r.%d.%d.mca' % key for key in regions}
    for key, content in regions.items():
        tool.write_region(os.path.join(out, 'r.%d.%d.mca' % key), content)
    for name in os.listdir(out):
        if name.startswith('r.') and name.endswith('.mca') and name not in names:
            os.remove(os.path.join(out, name))


def all_islands(roots, out, jobs):
    if out:
        os.makedirs(out, exist_ok=True)
    folders = index_roots(roots, os.path.join(out, '.index.json') if out else None, jobs)
    total = island_floors()[1]
    copies, lobbies = {}, {}
    print('%-60s %7s %7s  %s' % ('folder', 'chunks', 'solid', 'island (good floors of the known ones)'))
    for folder in sorted(folders):
        chunks = folders[folder]
        solid = [k for k, c in chunks.items() if c[1][3]]
        found = islands_of(chunks, folder) if solid else {}
        labels = []
        for island, part in found.items():
            if ISLANDS[island][1] == 'lobby':
                labels.append(island)
                lobbies.setdefault(island, []).append((len(solid), folder))
                continue
            labels.append('%s %d/%d' % (island, sum(c[1][8].get(island, (0, 0))[0] for c in part.values()), total[island]))
            for key, chunk in part.items():
                copies.setdefault(island, {}).setdefault(key, []).append(chunk + (folder,))
        print('%-60s %7d %7d  %s' % (folder[-60:], len(chunks), len(solid), ', '.join(labels) or ('unknown' if solid else 'empty')))
    lines = ['| Island | Folder | Chunks with blocks | Empty chunks | Known floors | Saved | From |', '|---|---|---|---|---|---|---|']
    for island, (title, kind, _, _) in ISLANDS.items():
        if kind == 'lobby' and island in lobbies:
            folder = max(lobbies[island])[1]
            chosen = {k: c + (folder,) for k, c in folders[folder].items()}
        elif island in copies:
            chosen = choose(copies[island])
        else:
            lines.append('| %s | missing | | | %s | | |' % (title, '0 of %d' % total[island] if total[island] else '-'))
            continue
        solid = [c for c in chosen.values() if c[1][3]]
        good = sum(c[1][8].get(island, (0, 0))[0] for c in chosen.values())
        days = sorted(time.strftime('%Y-%m-%d', time.gmtime(c[0])) for c in solid)
        sources = collections.Counter(c[3] for c in solid)
        lines.append('| %s | `%s` | %d | %d | %s | %s | %s |' % (
            title, island, len(solid), len(chosen) - len(solid), '%d of %d' % (good, total[island]) if total[island] else '-',
            days[0] if days[0] == days[-1] else '%s to %s, half since %s' % (days[0], days[-1], days[len(days) // 2]),
            '%d folder%s, most from `%s`' % (len(sources), 's' * (len(sources) > 1), '/'.join(sources.most_common(1)[0][0].split(os.sep)[-3:]))))
        if out:
            write_island(os.path.join(out, island), chosen)
    print()
    print('\n'.join(lines))
    if out:
        with open(os.path.join(out, 'README.md'), 'w', encoding='utf-8') as handle:
            handle.write('# Merged island terrain\n\nWritten by `scripts/bobby-island-report.py --merge` on %s; run it again after new Bobby '
                         'folders arrived.\n\n%s\n' % (time.strftime('%Y-%m-%d %H:%M'), '\n'.join(lines)))
            notes = os.path.join(out, 'NOTES.md')
            if os.path.exists(notes):
                with open(notes, encoding='utf-8') as extra:
                    handle.write('\n' + extra.read())
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--mithril-map', action='store_true', help='print a chunk map of the Mithril blocks per folder')
    parser.add_argument('--islands', action='store_true', help='table of all SkyBlock islands in the folders below the given roots')
    parser.add_argument('--merge', metavar='OUT', help='write one merged region folder per island to OUT (includes --islands)')
    parser.add_argument('--jobs', type=int, default=4, help='processes for --islands and --merge')
    parser.add_argument('folders', nargs='+')
    args = parser.parse_args()
    if args.islands or args.merge:
        return all_islands(args.folders, args.merge, args.jobs)

    folders = []
    for path in args.folders:
        if os.path.isdir(path):
            folder = Folder(path)
            folder.scan()
            folders.append(folder)
    folders.sort(key=lambda f: (0, int(f.name)) if f.name.isdigit() else (1, f.name))

    rng = random.Random(1)
    twins = {}
    for i, a in enumerate(folders):
        for b in folders[i + 1:]:
            share, common = same_map(a, b, rng)
            if share is not None and share > 0.5:
                twins.setdefault(a.name, []).append('%s (%.0f %%)' % (b.name, 100 * share))
                twins.setdefault(b.name, []).append('%s (%.0f %%)' % (a.name, 100 * share))

    print('%-6s %-32s %6s %-24s %-8s %8s %8s %8s %7s %8s %9s  %s' % (
        'folder', 'island', 'chunks', 'x..x / z..z', 'y', 'gray', 'prism', 'lblue', 'titan', 'glacite', 'hardstone',
        'same map as (equal blocks where they overlap)'))
    for f in folders:
        box = '%d..%d / %d..%d' % (f.bounds[0] * 16, f.bounds[1] * 16 + 15, f.bounds[2] * 16, f.bounds[3] * 16 + 15) if f.bounds else '-'
        print('%-6s %-32s %6d %-24s %-8s %8d %8d %8d %7d %8d %9d  %s' % (
            f.name, f.island(), len(f.sections), box, '%d..%d' % f.solid_y if f.solid_y else '-',
            f.count(b for b, t in MITHRIL_TIER.items() if t == 'gray'), f.count(b for b, t in MITHRIL_TIER.items() if t == 'prismarine'),
            f.blocks.get('minecraft:light_blue_wool', 0), f.blocks.get(TITANIUM, 0), f.blocks.get('minecraft:packed_ice', 0),
            f.blocks.get(HARD_STONE_GLACITE, 0), ', '.join(twins.get(f.name, [])) or '-'))

    for f in folders:
        if not f.island().startswith('Dwarven Mines'):
            continue
        print()
        print('%s: Mithril areas (64x64 boxes with at least 500 ore blocks: gray/prismarine/light blue Mithril, Titanium, y):' % f.name)
        boxes = {}
        for (cx, cz), ores in f.ore_chunks.items():
            entry = boxes.setdefault((cx >> 2, cz >> 2), [0, 0, 0, 0, 1 << 20, -(1 << 20), 0])
            for i in range(4):
                entry[i] += ores[i]
            entry[4] = min(entry[4], ores[4])
            entry[5] = max(entry[5], ores[5])
            entry[6] += 1
        for (bx, bz), e in sorted(boxes.items(), key=lambda kv: -sum(kv[1][:4])):
            if sum(e[:4]) < 500:
                continue
            print('  x %5d..%-5d z %5d..%-5d %6d / %5d / %5d / %4d  y %d..%d  (%d chunks)' % (
                bx * 64, bx * 64 + 63, bz * 64, bz * 64 + 63, e[0], e[1], e[2], e[3], e[4], e[5], e[6]))
        if args.mithril_map:
            xs = [c[0] for c in f.ore_chunks]
            zs = [c[1] for c in f.ore_chunks]
            print('  chunk map, x %d..%d left to right, z downwards; . = chunk without ores, blank = not cached, 1-9 = hundreds' % (
                min(xs) * 16, max(xs) * 16 + 15))
            for cz in range(min(zs), max(zs) + 1):
                cells = []
                for cx in range(min(xs), max(xs) + 1):
                    ores = f.ore_chunks.get((cx, cz))
                    cells.append(' ' if (cx, cz) not in f.sections else '.' if not ores else str(min(9, max(1, sum(ores[:4]) // 100))))
                print('  %6d %s' % (cz * 16, ''.join(cells)))
    return 0


if __name__ == '__main__':
    sys.exit(main())
