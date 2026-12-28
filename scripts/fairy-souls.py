#!/usr/bin/env python3
"""The Fairy Souls with a fixed place (FairySouls), from NotEnoughUpdates-REPO (where a soul hangs) and SkyHanni-REPO (where to stand near it).

The bundled file is also the memory: the found lists of the players name souls by `id`, so an id is never changed or given out twice. A soul
keeps its id, `needs` and `since` as long as it is at most KEEP blocks away from where it was (nearest to each other), or when MOVES says where
it went. Any other new place gets a new id, and the id of a soul that is gone goes to `retired`. `needs` is written into the file by hand
(docs/auto-fairy-souls.md has the words), `since` too: the SkyBlock version that added a soul, where that is known.

    python3 -I scripts/fairy-souls.py NEU_REPO SKYHANNI_REPO [--since VERSION] [--check]

--since marks the souls that are new in this run. --check writes nothing and fails when the bundled file is not what the two repos give.
Both repos are untrusted input, hence -I. After an update put the revisions into src/main/resources/assets/xclipsen/licenses.
"""
import argparse
import json
import math
import os
import re
import sys

FILE = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'src/main/resources/assets/xclipsen/data/fairy-souls.json')

# NEU's name of an island, IslandType, and the souls the game's "Fairy Souls Guide" counts there (2026-12-28).
ISLANDS = {
    'hub': ('HUB', 81), 'winter': ('WINTER', 5), 'farming_1': ('THE_FARMING_ISLANDS', 20), 'mining_1': ('GOLD_MINES', 15), 'mining_2': ('DEEP_CAVERNS', 22),
    'mining_3': ('DWARVEN_MINES', 15), 'fishing_1': ('BACKWATER_BAYOU', 5), 'lotus_atoll': ('LOTUS_ATOLL', 6), 'foraging_1': ('THE_PARK', 12),
    'foraging_2': ('GALATEA', 13), 'foraging_3': ('TORRHUS_CANYON', 12), 'combat_1': ('SPIDER_DEN', 19), 'combat_3': ('THE_END', 12),
    'crimson_isle': ('CRIMSON_ISLE', 29), 'dungeon_hub': ('DUNGEON_HUB', 7), 'safari': ('SAFARI', 4),
}
# Counted by the game, without a fixed place on these islands: Miscellaneous 17, The Rift 1.
ELSEWHERE = 18
# SkyHanni keeps the tunnels apart; the game counts them with the Dwarven Mines.
GRAPHS = {'GLACITE_TUNNELS': 'DWARVEN_MINES'}
# Where NEU is behind: SkyHanni and the wiki (2026-12-18) have the soul in the Spirit Cave here.
CORRECTED = {('THE_PARK', (-479, 107, -60)): (-475, 100, -65)}
# id -> new place, for a soul that went further than KEEP blocks and is still the same one to the game.
MOVES = {}

KEEP = 6.0
NODE = 6.0
NEEDS = {'aotv', 'boom', 'coins', 'dig', 'drop', 'fire', 'gate', 'gems', 'hotm', 'lava', 'parkour', 'quest', 'season', 'ticket', 'water'}


def neu_souls(repo):
    with open(os.path.join(repo, 'constants/fairy_souls.json'), encoding='utf-8') as file:
        data = json.load(file)
    unknown = [name for name, value in data.items() if isinstance(value, list) and name not in ISLANDS]
    if unknown:
        sys.exit(f'unknown islands: {unknown}')
    souls = {}
    for name, (island, size) in ISLANDS.items():
        places = [tuple(int(value) for value in place.split(',')) for place in data[name]]
        souls[island] = sorted(CORRECTED.get((island, place), place) for place in places)
        if len(set(souls[island])) != size:
            sys.exit(f'{island}: {len(set(souls[island]))} souls, the game counts {size}')
    if data['Max Souls'] != sum(map(len, souls.values())) + ELSEWHERE:
        sys.exit(f"NEU counts {data['Max Souls']} souls in all")
    return souls


def skyhanni_nodes(repo):
    folder = os.path.join(repo, 'constants/island_graphs')
    nodes = {}
    for name in sorted(os.listdir(folder)):
        island = os.path.splitext(name)[0]
        with open(os.path.join(folder, name), encoding='utf-8') as file:
            graph = json.load(file)
        found = [tuple(math.floor(float(value)) for value in node['Position'].split(':')) for node in graph.values() if 'fairy_soul' in (node.get('Tags') or [])]
        nodes.setdefault(GRAPHS.get(island, island), []).extend(found)
    return nodes


def pairs(left, right, limit):
    """{index in left: index in right}, one to one, nearest pairs first, none further apart than limit."""
    distances = sorted((math.dist(a, b), i, j) for i, a in enumerate(left) for j, b in enumerate(right))
    result, taken = {}, set()
    for distance, i, j in distances:
        if distance <= limit and i not in result and j not in taken:
            result[i] = j
            taken.add(j)
    return result


def new_id(island, at, used):
    base = name = f'{island.lower()}_{at[0]}_{at[1]}_{at[2]}'
    count = 1
    while name in used:
        count += 1
        name = f'{base}_{count}'
    return name


def build(old, neu, nodes, since):
    retired = list(old.get('retired', []))
    known = {soul['id']: soul for soul in old['souls']}
    used = {*known, *retired}
    lines = []
    for island, places in neu.items():
        before = [soul for soul in known.values() if soul['island'] == island]
        kept = pairs(places, [MOVES.get(soul['id'], soul['at']) for soul in before], KEEP)
        near = pairs(places, nodes.get(island, []), NODE)
        for i, at in enumerate(places):
            if i not in near:
                print(f'{island} {at}: SkyHanni knows no place near it, the soul itself stands in')
            soul = dict(before[kept[i]]) if i in kept else {'id': new_id(island, at, used), 'island': island, **({'since': since} if since else {})}
            used.add(soul['id'])
            unknown = set(soul.get('needs', [])) - NEEDS
            if unknown:
                sys.exit(f"{soul['id']}: unknown needs {sorted(unknown)}")
            line = {'id': soul['id'], 'island': island, 'at': list(at), 'near': list(nodes[island][near[i]] if i in near else at)}
            line.update({key: soul[key] for key in ('needs', 'since') if soul.get(key)})
            lines.append(line)
    kept_ids = {line['id'] for line in lines}
    return {'format': 1, 'retired': sorted({*retired, *(name for name in known if name not in kept_ids)}), 'souls': lines}


def text(data):
    souls = ',\n'.join('\t\t' + json.dumps(soul) for soul in data['souls'])
    return f'{{\n\t"format": {data["format"]},\n\t"retired": {json.dumps(data["retired"])},\n\t"souls": [\n{souls}\n\t]\n}}\n'


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    parser.add_argument('neu', help='a checkout of NotEnoughUpdates-REPO')
    parser.add_argument('skyhanni', help='a checkout of SkyHanni-REPO')
    parser.add_argument('--since', help='the SkyBlock version that added the souls that are new in this run, e.g. 0.29')
    parser.add_argument('--check', action='store_true', help='compare only')
    args = parser.parse_args()
    if args.since and not re.fullmatch(r'\d+(\.\d+){1,2}', args.since):
        sys.exit(f'not a version: {args.since}')
    current = ''
    if os.path.exists(FILE):
        with open(FILE, encoding='utf-8') as file:
            current = file.read()
    old = json.loads(current) if current else {'souls': []}
    data = build(old, neu_souls(args.neu), skyhanni_nodes(args.skyhanni), args.since)
    before, after = ({soul['id'] for soul in souls} for souls in (old['souls'], data['souls']))
    print(f'{len(after)} souls, {len(after - before)} new, {len(before - after)} gone')
    result = text(data)
    if args.check:
        if result != current:
            sys.exit(f'{FILE} is out of date')
        return
    with open(FILE, 'w', encoding='utf-8') as file:
        file.write(result)


if __name__ == '__main__':
    main()
