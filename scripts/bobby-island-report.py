#!/usr/bin/env python3
"""Tells which Hypixel mining island each Bobby world cache folder holds, read-only.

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
import gzip
import os
import random
import struct
import sys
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


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--mithril-map', action='store_true', help='print a chunk map of the Mithril blocks per folder')
    parser.add_argument('folders', nargs='+')
    args = parser.parse_args()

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
