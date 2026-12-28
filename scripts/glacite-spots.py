#!/usr/bin/env python3
"""The Glacite Tunnels' mining spots per ore and the ways between them (GlaciteSpots), from a Bobby world cache (or merged region folder).

Spots: every cell in the tunnels (z >= 208 and y <= --max-y: higher up stand the Dwarven Mines' houses, whose terracotta would count as
Umber) that a player can walk to from the Base Camp and back from. Per ore the cell that yields most is taken, its blocks count as gone, then
the next one, until a cell yields fewer than --min-ores (gemstones --min-gems); so no block counts twice. What a cell yields is mined out by
hand here: blocks within 4.5 of the eye with a face in sight, Mining Spread as in the mod (docs/testing.md), until the next break brings less
than half a full one. Times are those of 8,344 Mining Speed, 313 Mining Spread and 13.6 Gemstone Spread; other values hardly change the choice.

Ways: walked blocks from spot to spot (both directions averaged). Only the ways are written that no detour over other spots replaces within
--stretch; GlaciteSpots adds the rest up.

Needs numpy, scipy and numba. The region files are untrusted input, hence -I:

    uv run --no-project --with numpy,scipy,numba python -I scripts/glacite-spots.py data/islands/dwarven_mines \\
        src/main/resources/assets/xclipsen/data/glacite-spots.json --source "..."
"""
import argparse
import importlib.util
import json
import os
import sys

import numpy as np
from numba import njit, prange
from scipy import sparse
from scipy.sparse import csgraph

HERE = os.path.dirname(os.path.abspath(__file__))
sys.dont_write_bytecode = True
_spec = importlib.util.spec_from_file_location('glacite_tunnels_report', os.path.join(HERE, 'glacite-tunnels-report.py'))
tunnels = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(tunnels)
report = tunnels.report

# HypixelOres.family names and block strengths. White glass (Opal's colour) is only decoration in the tunnels.
METALS = {'glacite': 6000, 'umber': 5600, 'tungsten': 5600}
GEMS = {'blue': 4000, 'brown': 4000, 'green': 4000, 'black': 4000, 'red': 2500, 'lime': 3000, 'light_blue': 3000, 'orange': 3000, 'purple': 3000, 'yellow': 3500}
ORES = {**METALS, **{f'gemstone:{color}': strength for color, strength in GEMS.items()}}
FAMILY = {name: family for name, family in tunnels.FAMILIES.items() if family in METALS}
FAMILY.update({f'minecraft:{color}_stained_glass{pane}': f'gemstone:{color}' for color in GEMS for pane in ('', '_pane')})
# What the feet and the look pass through.
THIN = {*report.AIR, *(f'minecraft:{name}' for name in ('light', 'torch', 'wall_torch', 'redstone_torch', 'snow'))}
THIN_ENDS = ('_carpet', '_button', '_sign')
NO_FLOOR = {'minecraft:water', 'minecraft:lava'}
OPEN, SOLID, NOWHERE, FIRST_ORE = 0, 1, 2, 3
CAMP = (0, 128, 208)

SPEED, SPREAD, GEM_SPREAD = 8344.0, 3, 0.136
EYE, REACH, EDGE = 1.62, 4.5, 8
TURN_TICKS, TURN_TICKS_PER_BLOCK = 3.1, 1.2      # from one block to the next, by the engine's log
WORTH_IT = 0.45                                   # of a full break
SIDES = ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1))


def load(path):
    """The tunnels as codes [y, z, x] (OPEN, SOLID, NOWHERE, ores from FIRST_ORE on) with a margin of EDGE, and the block at its corner."""
    sections = {(cx, sy, cz): s for (cx, cz), column in tunnels.scan(path).sections.items() for sy, s in column.items() if cz >= 12 and 5 <= sy <= 11}
    low, high = np.min(list(sections), 0) * 16, np.max(list(sections), 0) * 16 + 16
    grid = np.full((high - low + 2 * EDGE)[[1, 2, 0]], NOWHERE, np.int8)
    codes = {}
    for (cx, sy, cz), section in sections.items():
        names = report.decode_section(section)
        if names is None:
            continue
        for name in set(names) - codes.keys():
            thin = name in THIN or name.endswith(THIN_ENDS)
            codes[name] = OPEN if thin else FIRST_ORE + list(ORES).index(FAMILY[name]) if name in FAMILY else NOWHERE if name in NO_FLOOR else SOLID
        y, z, x = np.array((sy, cz, cx)) * 16 - low[[1, 2, 0]] + EDGE
        grid[y:y + 16, z:z + 16, x:x + 16] = np.array([codes[name] for name in names], np.int8).reshape(16, 16, 16)
    return grid, low - EDGE


def walkable(grid, camp):
    """The cells a player gets to from [camp] and back from (a block up, without Jump Boost, and up to six down) and the ways between neighbours."""
    clear = grid == OPEN
    stands = np.zeros_like(clear)
    stands[1:-1] = ~clear[:-2] & (grid[:-2] != NOWHERE) & clear[1:-1] & clear[2:]
    stands[:EDGE] = stands[-EDGE:] = stands[:, :EDGE] = stands[:, -EDGE:] = stands[:, :, :EDGE] = stands[:, :, -EDGE:] = False
    cells = np.argwhere(stands)
    number = np.full(grid.shape, -1, np.int32)
    number[stands] = np.arange(len(cells))
    y, z, x = cells.T
    rows, columns, costs = [], [], []
    for dz, dx in ((0, 1), (1, 0), (0, -1), (-1, 0), (1, 1), (1, -1), (-1, 1), (-1, -1)):
        for dy in range(-6, 2):
            to = number[y + dy, z + dz, x + dx]
            ok = to >= 0
            if dy > 0:                                      # head room to jump
                ok &= clear[y + 2, z, x]
            for down in range(dy, 2):                       # an open shaft to fall
                ok &= clear[y + down, z + dz, x + dx]
            for body in range(max(0, dy), max(0, dy) + 2):  # no corner cut
                ok &= clear[y + body, z + dz, x] & clear[y + body, z, x + dx] | (dz == 0 or dx == 0)
            rows.append(np.flatnonzero(ok))
            columns.append(to[ok])
            costs.append(np.full(ok.sum(), np.hypot(dz, dx) + (0.3 if dy > 0 else 0.0)))
    graph = sparse.csr_matrix((np.concatenate(costs), (np.concatenate(rows), np.concatenate(columns))), shape=(len(cells),) * 2)
    _, part = csgraph.connected_components(graph, connection='strong')
    home = np.argmin(np.abs(cells - camp).sum(1))
    kept = part == part[home]
    return cells[kept], graph[kept][:, kept]


@njit(cache=False)
def open_beside(grid, y, z, x):
    for dy, dz, dx in SIDES:
        if grid[y + dy, z + dz, x + dx] == OPEN:
            return True
    return False


@njit(cache=False)
def seen(grid, stand, y, z, x):
    """A face of the block that points to the eye and has a free line to it."""
    ey, ez, ex = stand[0] + EYE, stand[1] + 0.5, stand[2] + 0.5
    for dy, dz, dx in SIDES:
        ty, tz, tx = y + 0.5 + dy * 0.501 - ey, z + 0.5 + dz * 0.501 - ez, x + 0.5 + dx * 0.501 - ex
        if grid[y + dy, z + dz, x + dx] != OPEN or ty * dy + tz * dz + tx * dx >= 0:
            continue
        steps = int((ty * ty + tz * tz + tx * tx) ** 0.5 * 6) + 1
        for step in range(1, steps):
            part = step / steps
            if grid[int(ey + ty * part), int(ez + tz * part), int(ex + tx * part)] != OPEN:
                break
        else:
            return True
    return False


@njit(cache=False)
def in_reach(stand, y, z, x):
    ey, ez, ex = stand[0] + EYE, stand[1] + 0.5, stand[2] + 0.5
    dy, dz, dx = max(y - ey, 0.0, ey - y - 1), max(z - ez, 0.0, ez - z - 1), max(x - ex, 0.0, ex - x - 1)
    return dy * dy + dz * dz + dx * dx <= REACH * REACH


@njit(cache=False)
def around(stand):
    return [(y, z, x) for y in range(stand[0] - 4, stand[0] + 7) for z in range(stand[1] - 5, stand[1] + 6) for x in range(stand[2] - 5, stand[2] + 6)
            if in_reach(stand, y, z, x)]


@njit(cache=False, parallel=True)
def count_seen(grid, ore, stands):
    """Blocks of [ore] in reach and in sight of every stand."""
    counts = np.zeros(len(stands), np.int64)
    for i in prange(len(stands)):
        n = 0
        for y, z, x in around(stands[i]):
            if grid[y, z, x] == ore and open_beside(grid, y, z, x) and seen(grid, stands[i], y, z, x):
                n += 1
        counts[i] = n
    return counts


@njit(cache=False)
def spread(grid, ore, stand, y, z, x):
    """The blocks Mining Spread may take with (y, z, x): nearest ring first, a layer up and down, never below the feet."""
    found = [(0, 0, 0)][:0]
    low = y if y == stand[0] else y - 1
    for ring in range(1, 4):
        for yy in range(low, y + 2):
            for zz in range(z - ring, z + ring + 1):
                for xx in range(x - ring, x + ring + 1):
                    if max(abs(yy - y), abs(zz - z), abs(xx - x)) == ring and grid[yy, zz, xx] == ore and open_beside(grid, yy, zz, xx):
                        found.append((yy, zz, xx))
        if len(found) >= SPREAD:
            break
    return found[:SPREAD]


@njit(cache=False)
def mine_out(grid, ore, gem, ticks, stand):
    """Mines from [stand] until a break is no longer worth it; the blocks it took (they stay gone in [grid])."""
    gone = OPEN if gem or ore == FIRST_ORE else SOLID        # gemstones and Glacite leave air, the metals bedrock
    full = (1 + (GEM_SPREAD if gem else SPREAD)) / (ticks + TURN_TICKS + TURN_TICKS_PER_BLOCK)
    taken = [(0, 0, 0)][:0]
    cells, last = around(stand), (0, 0, 0)
    while True:
        best, pick = WORTH_IT * full, (0, 0, 0)
        for y, z, x in cells:
            if grid[y, z, x] != ore or not open_beside(grid, y, z, x):
                continue
            away = 1.5 if not taken else ((y - last[0]) ** 2 + (z - last[1]) ** 2 + (x - last[2]) ** 2) ** 0.5
            time = ticks + TURN_TICKS + TURN_TICKS_PER_BLOCK * away
            if (1 + (GEM_SPREAD if gem else SPREAD)) / time <= best:
                continue
            more = len(spread(grid, ore, stand, y, z, x))
            rate = (1 + (GEM_SPREAD * min(more, 1) if gem else more)) / time
            if rate > best and seen(grid, stand, y, z, x):
                best, pick = rate, (y, z, x)
        if pick[0] == 0:
            return taken
        blocks = [pick]
        if not gem:
            blocks.extend(spread(grid, ore, stand, *pick))
        for y, z, x in blocks:
            grid[y, z, x] = gone
        taken.extend(blocks)
        last = pick


def cover(grid, cells, family, least, most):
    """The spots of [family]: (index of the cell, blocks), each with blocks of its own."""
    ore, gem = FIRST_ORE + list(ORES).index(family), family not in METALS
    ticks = max(4, round(ORES[family] * 30 / SPEED))
    grid = grid.copy()
    counts = count_seen(grid, ore, cells)
    spots = []
    while len(spots) < most:
        best = []
        chosen = None
        for i in np.argsort(-counts, kind='stable')[:24]:
            if counts[i] < least * 0.4:
                break
            trial = grid[tuple(slice(max(0, c - 12), c + 13) for c in cells[i])].copy()
            stand = np.minimum(cells[i], 12)
            blocks = mine_out(trial, ore, gem, ticks, stand)
            if len(blocks) > len(best):
                best, chosen = blocks, i
        if len(best) < least:
            break
        mine_out(grid, ore, gem, ticks, cells[chosen])
        near = np.abs(cells - cells[chosen]).max(1) <= 14
        counts[near] = count_seen(grid, ore, cells[near])
        spots.append((int(chosen), len(best)))
    return sorted(spots, key=lambda spot: -spot[1])


def ways(graph, spots, stretch):
    """[a, b, blocks] of the ways between [spots] that no detour over others replaces."""
    length = csgraph.dijkstra(graph, indices=spots)[:, spots]
    length = np.maximum((length + length.T) / 2, 1)
    known = np.full(length.shape, np.inf)
    np.fill_diagonal(known, 0)
    kept = []
    first, second = np.triu_indices(len(spots), 1)
    for k in np.argsort(length[first, second], kind='stable'):
        a, b = first[k], second[k]
        way = round(length[a, b])
        if known[a, b] > stretch * way:
            kept.append([int(a), int(b), way])
            known = np.minimum(known, np.minimum(known[:, [a]] + way + known[[b]], known[:, [b]] + way + known[[a]]))
    return kept


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('folder')
    parser.add_argument('out')
    parser.add_argument('--max-y', type=int, default=175, help='highest y of ore and feet (the tunnels end below 170)')
    parser.add_argument('--min-ores', type=int, default=15, help='least blocks of a spot')
    parser.add_argument('--min-gems', type=int, default=8)
    parser.add_argument('--max-spots', type=int, default=60, help='spots per ore at most')
    parser.add_argument('--stretch', type=float, default=1.2, help='how much longer a detour over other spots may be')
    parser.add_argument('--source', default='', help='where the cache came from, for the file header')
    args = parser.parse_args()

    grid, corner = load(args.folder)
    origin = corner[[1, 2, 0]]
    cells, graph = walkable(grid, np.array(CAMP)[[1, 2, 0]] - origin)
    print(f'{len(cells)} cells to stand on')
    outside = np.zeros_like(grid, bool)
    outside[args.max_y - origin[0] + 1:] = outside[:, :tunnels.TUNNELS_MIN_Z - origin[1]] = True
    grid[outside & (grid >= FIRST_ORE)] = SOLID
    y, z, x = cells.T
    # Not on ore, which somebody may mine, and with head room on deep snow as well.
    inside = np.flatnonzero((y + origin[0] <= args.max_y) & (z + origin[1] >= tunnels.TUNNELS_MIN_Z) & (grid[y - 1, z, x] == SOLID) & (grid[y + 2, z, x] == OPEN))

    result, indices = {}, []
    for family in ORES:
        spots = cover(grid, cells[inside], family, args.min_ores if family in METALS else args.min_gems, args.max_spots)
        indices += [int(inside[i]) for i, _ in spots]
        result[family] = [[int(c) for c in (cells[inside[i]] + origin)[[2, 0, 1]]] + [blocks] for i, blocks in spots]
        found = [blocks for _, blocks in spots]
        print(f'{family:<20} {len(found):>3} spots, {sum(found):>5} blocks, median {np.median(found or [0]):.0f}, best {max(found, default=0)}', flush=True)
    links = ways(graph, np.array(indices), args.stretch)
    print(f'{len(indices)} spots, {len(links)} ways')

    out = {
        'version': 2,
        'about': 'Glacite Tunnels mining spots per ore: [x, y, z (feet cell), blocks], and the ways between them: [spot, spot, blocks walked], '
                 'spots counted through all ores. Generated by scripts/glacite-spots.py.',
        'source': args.source,
        'spots': result,
        'ways': links,
    }
    with open(args.out, 'w', encoding='utf-8') as handle:
        json.dump(out, handle, separators=(',', ':'))
        handle.write('\n')
    print(f'wrote {args.out}, {os.path.getsize(args.out)} bytes')


if __name__ == '__main__':
    sys.exit(main())
