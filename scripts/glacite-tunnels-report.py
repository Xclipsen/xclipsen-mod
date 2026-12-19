#!/usr/bin/env python3
"""How much of the Glacite Tunnels a Bobby world cache (or merged region folder) holds, read-only.

The commission walker's sim world (docs/commission-walker.md) needs the tunnels: their Glacite Hard Stone (infested
stone) and ores. This prints the tunnels' chunk bounds, a chunk map (which chunks are cached and how much tunnel rock
they hold) and, per ore family, how many blocks there are and how many have a face touching air (only those can be
mined from a walkway). Run it with `python3 -I`, since the region files are untrusted input:

    python3 -I scripts/glacite-tunnels-report.py data/bobby-hypixel-2026-12-19b/mc.hypixel.net/0/minecraft/overworld/679
    python3 -I scripts/glacite-tunnels-report.py --no-map data/glacite-region other/679    # several folders, each alone

Blocks (Hypixel SkyBlock wiki, Glacite Tunnels): Glacite = packed ice; Umber = terracotta, brown terracotta, smooth red
sandstone; Tungsten = clay, infested cobblestone; Aquamarine/Citrine/Peridot/Onyx = blue/brown/green/black stained
glass and panes. The tunnels lie south of the Dwarven Base Camp (z >= 208 in the cached Dwarven Mines).
"""
import argparse
import importlib.util
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
# Loading the sibling script must not leave a __pycache__ folder in scripts/.
sys.dont_write_bytecode = True
_spec = importlib.util.spec_from_file_location('bobby_island_report', os.path.join(HERE, 'bobby-island-report.py'))
report = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(report)

TUNNELS_MIN_Z = 208
HARD_STONE = 'minecraft:infested_stone'
FAMILIES = {
    'minecraft:packed_ice': 'glacite',
    'minecraft:terracotta': 'umber', 'minecraft:brown_terracotta': 'umber', 'minecraft:smooth_red_sandstone': 'umber',
    'minecraft:clay': 'tungsten', 'minecraft:infested_cobblestone': 'tungsten',
    'minecraft:blue_stained_glass': 'aquamarine', 'minecraft:blue_stained_glass_pane': 'aquamarine',
    'minecraft:brown_stained_glass': 'citrine', 'minecraft:brown_stained_glass_pane': 'citrine',
    'minecraft:green_stained_glass': 'peridot', 'minecraft:green_stained_glass_pane': 'peridot',
    'minecraft:black_stained_glass': 'onyx', 'minecraft:black_stained_glass_pane': 'onyx',
}
ORDER = ['glacite', 'umber', 'tungsten', 'aquamarine', 'citrine', 'peridot', 'onyx']
OPEN = set(report.AIR) | {'minecraft:bedrock'}


def scan(path):
    folder = report.Folder(path)
    for name in sorted(os.listdir(path)):
        parts = name.split('.')
        if len(parts) != 4 or parts[0] != 'r' or parts[3] != 'mca':
            continue
        before = len(folder.sections)
        try:
            for cx, cz, nbt in report.chunks_of(os.path.join(path, name)):
                folder.sections[(cx, cz)] = {s.get('Y', 0): s for s in nbt.get('sections') or [] if isinstance(s, dict)}
        except (OSError, ValueError) as error:
            print(f'  {name}: unreadable ({error}), skipped')
        print(f'  {name}: {len(folder.sections) - before} chunks')
    return folder


def analyse(folder):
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

    chunks = {}  # (cx, cz) -> hard stone count, for chunks south of the base camp
    totals = {family: [0, 0] for family in ORDER}  # all, exposed
    per_chunk_ores = {}
    y_range = [1 << 20, -(1 << 20)]
    for (cx, cz), sections in folder.sections.items():
        if cz * 16 + 15 < TUNNELS_MIN_Z:
            continue
        hard = 0
        for sy in sections:
            section = names(cx, cz, sy)
            if section is None:
                continue
            for index, name in enumerate(section):
                if name == HARD_STONE:
                    hard += 1
                    continue
                family = FAMILIES.get(name)
                if family is None:
                    continue
                x = cx * 16 + (index & 15)
                z = cz * 16 + ((index >> 4) & 15)
                y = sy * 16 + (index >> 8)
                if z < TUNNELS_MIN_Z:
                    continue
                totals[family][0] += 1
                exposed = any(block(x + dx, y + dy, z + dz) in OPEN for dx, dy, dz in
                              ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1)))
                if exposed:
                    totals[family][1] += 1
                    per_chunk_ores[(cx, cz)] = per_chunk_ores.get((cx, cz), 0) + 1
                    y_range[0] = min(y_range[0], y)
                    y_range[1] = max(y_range[1], y)
        chunks[(cx, cz)] = hard
    return chunks, totals, per_chunk_ores, y_range


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('folders', nargs='+')
    parser.add_argument('--no-map', action='store_true', help='leave out the chunk map')
    args = parser.parse_args()
    for path in args.folders:
        print(f'== {path}')
        folder = scan(path)
        chunks, totals, per_chunk_ores, y_range = analyse(folder)
        tunnel = [key for key, hard in chunks.items() if hard >= 200]
        if not tunnel:
            print('  no Glacite Tunnels chunks (Glacite Hard Stone south of z 208)')
            continue
        min_x = min(c[0] for c in tunnel) * 16
        max_x = max(c[0] for c in tunnel) * 16 + 15
        min_z = min(c[1] for c in tunnel) * 16
        max_z = max(c[1] for c in tunnel) * 16 + 15
        print(f'  tunnel chunks (>= 200 Glacite Hard Stone): {len(tunnel)}, block box x {min_x}..{max_x}, z {min_z}..{max_z}')
        print(f'  exposed ores between y {y_range[0]} and {y_range[1]}')
        missing = [(cx, cz) for cx in range(min_x >> 4, (max_x >> 4) + 1) for cz in range(min_z >> 4, (max_z >> 4) + 1)
                   if (cx, cz) not in folder.sections]
        print(f'  chunks inside that box not cached at all: {len(missing)}')
        print('  family       blocks   exposed')
        for family in ORDER:
            print(f'  {family:<11}{totals[family][0]:>8}{totals[family][1]:>10}')
        if args.no_map:
            continue
        print('  chunk map (x across, z down): # tunnel rock with exposed ores, + tunnel rock, . cached, space not cached')
        for cz in range(min_z >> 4, (max_z >> 4) + 1):
            row = []
            for cx in range(min_x >> 4, (max_x >> 4) + 1):
                if (cx, cz) not in folder.sections:
                    row.append(' ')
                elif chunks.get((cx, cz), 0) >= 200:
                    row.append('#' if per_chunk_ores.get((cx, cz), 0) >= 20 else '+')
                else:
                    row.append('.')
            print(f'  z{cz * 16:>5} ' + ''.join(row))


if __name__ == '__main__':
    sys.exit(main())
