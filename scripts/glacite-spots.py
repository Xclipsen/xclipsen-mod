#!/usr/bin/env python3
"""The Commission Macro's fixed mining spots per Glacite Tunnels ore, from a Bobby world cache (or merged region folder).

For every standing cell in the tunnels (z >= 208 and y <= --max-y: a floor block, two blocks of air above it; higher up
stand the Dwarven Mines' stone brick and dark oak houses, whose terracotta would count as Umber) this counts the exposed
blocks of each ore family (a face touching air) whose centre lies within the walker's reach (4.5 blocks) of the
standing eye; the best cells per family, at least --spacing blocks apart, become the spot list the macro travels to when
no spot for a commission's ore is in the loaded area. Ore families as HypixelOres names them: glacite, umber, tungsten,
gemstone:blue (Aquamarine), gemstone:brown (Citrine), gemstone:green (Peridot), gemstone:black (Onyx). Line of sight
is not checked: in game the walker still picks the cell's best ores from where it stands.

Run it with `python3 -I`, since the region files are untrusted input:

    python3 -I scripts/glacite-spots.py data/glacite-region src/main/resources/assets/xclipsen/data/glacite-spots.json
"""
import argparse
import importlib.util
import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.dont_write_bytecode = True
_spec = importlib.util.spec_from_file_location('glacite_tunnels_report', os.path.join(HERE, 'glacite-tunnels-report.py'))
tunnels = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(tunnels)
report = tunnels.report

# The report's family names -> HypixelOres.family names.
FAMILY_IDS = {
    'glacite': 'glacite', 'umber': 'umber', 'tungsten': 'tungsten', 'aquamarine': 'gemstone:blue',
    'citrine': 'gemstone:brown', 'peridot': 'gemstone:green', 'onyx': 'gemstone:black',
}
AIR = set(report.AIR)
OPEN = tunnels.OPEN
EYE = 1.62
SIDES = ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('folder')
    parser.add_argument('out')
    parser.add_argument('--reach', type=float, default=4.5)
    parser.add_argument('--spacing', type=float, default=10.0, help='least distance between two spots of one ore')
    parser.add_argument('--max-spots', type=int, default=48, help='spots per ore at most')
    parser.add_argument('--min-ores', type=int, default=8, help='least exposed ores in reach (gemstones: a third)')
    parser.add_argument('--max-y', type=int, default=175, help='highest feet y (the tunnels end below 170)')
    parser.add_argument('--source', default='', help='where the cache came from, for the file header')
    args = parser.parse_args()

    folder = tunnels.scan(args.folder)
    decoded = {}

    def names(cx, cz, sy):
        key = (cx, cz, sy)
        if key not in decoded:
            section = folder.sections.get((cx, cz), {}).get(sy)
            decoded[key] = report.decode_section(section) if section else None
        return decoded[key]

    def block(x, y, z):
        section = names(x >> 4, z >> 4, y >> 4)
        return section[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] if section else None

    # Exposed ores per family.
    ores = {family: [] for family in FAMILY_IDS}
    for (cx, cz), sections in folder.sections.items():
        if cz * 16 + 15 < tunnels.TUNNELS_MIN_Z:
            continue
        for sy in sections:
            section = names(cx, cz, sy)
            if section is None:
                continue
            for index, name in enumerate(section):
                family = tunnels.FAMILIES.get(name)
                if family is None:
                    continue
                x = cx * 16 + (index & 15)
                z = cz * 16 + ((index >> 4) & 15)
                y = sy * 16 + (index >> 8)
                if z < tunnels.TUNNELS_MIN_Z:
                    continue
                if any(block(x + dx, y + dy, z + dz) in OPEN for dx, dy, dz in SIDES):
                    ores[family].append((x, y, z))
    print('exposed ores: ' + ', '.join(f'{family} {len(found)}' for family, found in ores.items()))

    # Each exposed ore counts for every feet cell whose standing eye reaches its centre.
    reach = args.reach
    span = int(math.ceil(reach)) + 1
    offsets = []
    for dx in range(-span, span + 1):
        for dz in range(-span, span + 1):
            for dy in range(-span - 2, span + 1):
                # feet cell (fx, fy, fz) = ore - (dx, dy, dz); eye at feet + (0.5, EYE, 0.5), ore centre + 0.5
                ex, ey, ez = dx, dy + 0.5 - EYE, dz
                if ex * ex + ey * ey + ez * ez <= reach * reach:
                    offsets.append((dx, dy, dz))
    standable = {}

    def stands(x, y, z):
        key = (x, y, z)
        if key not in standable:
            floor = block(x, y - 1, z)
            standable[key] = (
                z >= tunnels.TUNNELS_MIN_Z and y <= args.max_y and floor is not None and floor not in OPEN
                and block(x, y, z) in AIR and block(x, y + 1, z) in AIR
            )
        return standable[key]

    result = {}
    for family, found in ores.items():
        counts = {}
        for (x, y, z) in found:
            for dx, dy, dz in offsets:
                key = (x - dx, y - dy, z - dz)
                counts[key] = counts.get(key, 0) + 1
        least = args.min_ores if family in ('glacite', 'umber', 'tungsten') else max(2, args.min_ores // 3)
        ranked = sorted(((count, cell) for cell, count in counts.items() if count >= least), key=lambda item: (-item[0], item[1]))
        spots = []
        for count, (x, y, z) in ranked:
            if len(spots) >= args.max_spots:
                break
            if not stands(x, y, z):
                continue
            if any((x - sx) ** 2 + (y - sy) ** 2 + (z - sz) ** 2 < args.spacing ** 2 for sx, sy, sz, _ in spots):
                continue
            spots.append((x, y, z, count))
        result[FAMILY_IDS[family]] = [list(spot) for spot in spots]
        best = spots[0][3] if spots else 0
        print(f'{FAMILY_IDS[family]:<15} {len(spots):>3} spots, best {best} ores in reach')

    out = {
        'version': 1,
        'about': 'Commission Macro mining spots per Glacite Tunnels ore: [x, y, z (feet cell), exposed ores in reach]. '
                 'Generated by scripts/glacite-spots.py.',
        'source': args.source,
        'reach': reach,
        'spots': result,
    }
    with open(args.out, 'w', encoding='utf-8') as handle:
        json.dump(out, handle, separators=(',', ':'))
        handle.write('\n')
    print(f'wrote {args.out}')


if __name__ == '__main__':
    sys.exit(main())
