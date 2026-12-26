#!/usr/bin/env python3
"""Checks the travel pads of the mod (`assets/xclipsen/data/pads.json`) against the merged island maps.

    python3 -I scripts/travel-pads-check.py [data/islands]

The maps come from `scripts/bobby-island-report.py --merge` (docs/testing.md); an island without a map is skipped. For every
island it tells
- BOX: a pad with a slime or portal box (`sure` names the terrain) that does not hold as much of it as it should: every block
  of the box, or `blocks` of them where the line says so (round pads). So a pad that moved by one block shows up too,
- LANDS: a landing where nobody can stand (feet and head free, a block below), or which the map does not have,
- UNLISTED: slime and portal blocks in no box, joined into patches: new pads, or decoration.
Run it after an island changed or was mapped anew. Exit code 1 with a BOX or LANDS line.
"""
import importlib.util
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PADS = os.path.join(HERE, '..', 'src', 'main', 'resources', 'assets', 'xclipsen', 'data', 'pads.json')
FOLDERS = {'HUB': 'hub', 'THE_PARK': 'the_park', 'GALATEA': 'galatea', 'TORRHUS_CANYON': 'torrhus_canyon', 'THE_END': 'the_end',
           'SPIDER_DEN': 'spiders_den', 'GOLD_MINES': 'golemforge', 'DEEP_CAVERNS': 'deep_caverns', 'THE_FARMING_ISLANDS': 'farming_islands',
           'CRIMSON_ISLE': 'crimson', 'DWARVEN_MINES': 'dwarven_mines', 'THE_RIFT': 'rift', 'DUNGEON_HUB': 'dungeon_hub', 'WINTER': 'jerrys_workshop',
           'LOTUS_ATOLL': 'lotus_atoll', 'BACKWATER_BAYOU': 'backwater_bayou', 'SAFARI': 'critter_safari', 'CRYSTAL_HOLLOWS': 'crystal_hollows'}
PAD_BLOCKS = {'minecraft:slime_block', 'minecraft:end_portal', 'minecraft:nether_portal', 'minecraft:end_gateway'}


def report_module():
    spec = importlib.util.spec_from_file_location('bobby_island_report', os.path.join(HERE, 'bobby-island-report.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def read_island(bobby, folder, wanted):
    """({(x, y, z)} of every pad block, {(x, y, z): name} of the [wanted] cells)."""
    pads, names = set(), {}
    sections = {}
    for x, y, z in wanted:
        sections.setdefault((x >> 4, y >> 4, z >> 4), []).append((x, y, z))
    for name in sorted(os.listdir(folder)):
        if not (name.startswith('r.') and name.endswith('.mca')):
            continue
        for cx, cz, nbt in bobby.chunks_of(os.path.join(folder, name)):
            for section in nbt.get('sections') or []:
                sy = section.get('Y', 0)
                cells = sections.get((cx, sy, cz), ())
                palette = {bobby.palette_name(entry) for entry in (section.get('block_states') or {}).get('palette') or []}
                if not cells and not palette & PAD_BLOCKS:
                    continue
                blocks = bobby.decode_section(section) or ['minecraft:air'] * 4096
                for x, y, z in cells:
                    names[(x, y, z)] = blocks[(y & 15) * 256 + (z & 15) * 16 + (x & 15)]
                if palette & PAD_BLOCKS:
                    pads.update((cx * 16 + i % 16, sy * 16 + i // 256, cz * 16 + i // 16 % 16) for i, block in enumerate(blocks) if block in PAD_BLOCKS)
    return pads, names


def patches(cells):
    """The cells joined with their neighbours (corners too), as sets."""
    left = set(cells)
    while left:
        patch, todo = set(), [left.pop()]
        while todo:
            x, y, z = cell = todo.pop()
            patch.add(cell)
            near = {(x + i, y + j, z + k) for i in (-1, 0, 1) for j in (-1, 0, 1) for k in (-1, 0, 1)} & left
            left -= near
            todo += near
        yield patch


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, '..', 'data', 'islands')
    with open(PADS, encoding='utf-8') as handle:
        pads = json.load(handle)['pads']
    bobby = report_module()
    bad = 0
    for island, name in FOLDERS.items():
        folder = os.path.join(root, name)
        mine = [pad for pad in pads if pad['island'] == island]
        if not os.path.isdir(folder):
            print(f'{island}: no map in {folder}, {len(mine)} pads unchecked')
            continue
        landings = {tuple(pad['lands']) for pad in mine if 'lands' in pad}
        blocks, names = read_island(bobby, folder, {(x, y + dy, z) for x, y, z in landings for dy in (-1, 0, 1)})
        listed = set()
        for pad in mine:
            x0, y0, z0, x1, y1, z1 = pad['box']
            box = {(x, y, z) for x in range(x0, x1 + 1) for y in range(y0, y1 + 1) for z in range(z0, z1 + 1)}
            listed |= box
            there, wanted = len(box & blocks), pad.get('blocks', len(box))
            if 'terrain' in pad['sure'] and there != wanted:
                bad += 1
                print(f'{island}: BOX {pad["box"]} holds {there} blocks of slime or portal, not {wanted}')
        for x, y, z in sorted(landings):
            below, feet, head = (names.get((x, y + dy, z)) for dy in (-1, 0, 1))
            if None in (below, feet, head):
                bad += 1
                print(f'{island}: LANDS {x} {y} {z} is not on the map')
            elif bobby.passable(below) or not bobby.passable(feet) or not bobby.passable(head):
                bad += 1
                print(f'{island}: LANDS {x} {y} {z} nobody can stand there: {below}, {feet}, {head}')
        for patch in sorted(patches(blocks - listed), key=len, reverse=True):
            low, high = (tuple(pick(cell[axis] for cell in patch) for axis in range(3)) for pick in (min, max))
            print(f'{island}: UNLISTED {len(patch)} blocks {low} to {high}')
        print(f'{island}: {len(mine)} pads, {len(landings)} landings checked')
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main())
