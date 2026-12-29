#!/usr/bin/env python3
"""The NPCs /xclipsen path knows (NpcList), from SkyHanni-REPO (the nodes tagged `npc` of its island graphs) and, for those it lacks, from
NotEnoughUpdates-REPO and a few read off the SkyBlock wiki.

An entry is one NPC on one island: its name for the command, every place it is known to stand at, and in `also` what else it is called. By those
names it is found in the command and recognised in the game, there without what is in brackets. SkyHanni's labels stay the name also where they are
what an NPC does ("Bank (Mage)"). The places are given as they are in the sources, whose y is the block of the feet or one above it.

    python3 -I scripts/npcs.py SKYHANNI_REPO NEU_REPO [--check]

--check writes nothing and fails when the bundled file is not what the two repos give. Both repos are untrusted input, hence -I. After an update
put the revisions into src/main/resources/assets/xclipsen/licenses.
"""
import argparse
import json
import math
import os
import re
import sys

FILE = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'src/main/resources/assets/xclipsen/data/npcs.json')

# SkyHanni keeps the tunnels apart, the game does not. The main lobby is not SkyBlock.
GRAPHS = {'GLACITE_TUNNELS': 'DWARVEN_MINES'}
LEFT_OUT = {'MAIN_LOBBY'}

# SkyHanni's label -> the right name; the label is kept in `also`. Two labels of one name are one NPC.
RENAMED = {
    ('DWARVEN_MINES', 'Block Guide'): 'Fragilis', ('DWARVEN_MINES', 'Gemstone Grinder'): 'Geo', ('DWARVEN_MINES', 'Rail System'): 'Ticket Master (Glacite Tunnels)',
    ('DWARVEN_MINES', 'Ticket Master'): 'Ticket Master (Glacite Tunnels)', ('GALATEA', 'Forest Essence Shop'): 'Rosemary', ('GALATEA', 'Murkwater Loch'): 'Dax',
    ('CRIMSON_ISLE', 'Queen Nyx (Mage)'): 'Queen Nyx', ('HUB', 'Britette'): 'Brigette', ('HUB', 'Feast Baker Scolt'): 'Feast Baker Scott',
    ('THE_RIFT', 'Madame Eleanor 2'): 'Madame Eleanor Q. Goldsworth II',
    **{('THE_RIFT', f'Argofay Trafficker/{part}'): f'Argofay Trafficker ({part})' for part in ('Helmet', 'Chestplate', 'Leggings', 'Boots')},
}
# What the name tag says, or another name players know.
ALSO = {
    ('CRIMSON_ISLE', 'Auction House (Mage)'): ['Elmar'], ('CRIMSON_ISLE', 'Auction Master (Barbarian)'): ['Bromm'], ('CRIMSON_ISLE', 'Bank (Barbarian)'): ['Bruto'],
    ('CRIMSON_ISLE', 'Bank (Mage)'): ['Belanor'], ('CRIMSON_ISLE', 'Bazaar (Barbarian)'): ['Barter'], ('CRIMSON_ISLE', 'Bazaar (Mage)'): ['Selenar'],
    ('BACKWATER_BAYOU', 'Captain Baha'): ['Baha'], ('LOTUS_ATOLL', 'Captain Baha'): ['Baha'], ('HUB', 'Baha'): ['Captain Baha'],
    ('DUNGEON_HUB', 'Hub Selector'): ['Dungeon Hub Selector'], ('DWARVEN_MINES', 'Forge Foreman'): ['Fred'], ('HUB', 'Bazaar'): ['Bazaar Agent'],
    ('HUB', 'Carpenter Apprentice'): ['Apprentice'], ('HUB', 'Discord'): ['Hypixel Discord'], ('HUB', 'Librarian'): ['Master Librarian'], ('HUB', 'Piggy'): ['Pig Shop'],
    ('HUB', 'Vargul'): ['Vargul the Unearthed'],
    ('THE_PARK', 'Melancholic Viking'): ['Joyful Viking'], ('THE_PARK', 'Romeo & Juliette'): ['Romeo', 'Juliette'],
    ('THE_RIFT', 'Fairylosopher at the Bottom'): ['Fairylosopher'], ('THE_RIFT', 'Fairylosopher at the Top'): ['Fairylosopher'],
    ('THE_RIFT', 'Transfigured Seraphine'): ['Seraphine'],
}
# Those SkyHanni lacks: NEU's name -> IslandType and the island in NEU's words.
FROM_NEU = {
    'CRIMSON_ISLE': ('crimson_isle', ['Kuudra Gatekeeper', 'Master Tao']),
    'DWARVEN_MINES': ('mining_3', ['Bomin', 'Brarnas', 'Dalir', 'Fossil Excavator', 'Researcher Jade', 'Resident Neighbor', 'Resident Snooty', 'Thondin']),
    'HUB': ('hub', ['Baker', 'Billy Joe', 'Jimmy', "Scorpius' Ex-Lawyer", 'Tyashoi Alchemist', 'Vargul', "Wizard's Assistant"]),
    'TORRHUS_CANYON': ('foraging_3', ['Hooded Occultist']),
    'WINTER': ('winter', ['Generow', 'Hendrik']),
}
# Read off the wiki (2026-12-18): those neither of them has, and more places of those that move about.
FROM_WIKI = {
    ('CRIMSON_ISLE', 'Dean'): [(-122, 82, -753)],
    ('CRIMSON_ISLE', 'Elle'): [
        (-372, 117, -980), (-361, 86, -518), (-564, 98, -682), (-596, 108, -672), (-126, 92, -762), (-369, 113, -1026), (-488, 95, -653), (-507, 98, -631),
        (-588, 115, -687), (-103, 130, -918),
    ],
    ('CRIMSON_ISLE', 'Grelius'): [(-529, 104, -921), (-377, 117, -977), (-120, 82, -759)],
    ('CRIMSON_ISLE', 'Keran'): [(-562, 98, -688)],
    ('CRIMSON_ISLE', 'Krevius'): [(-525, 104, -924), (-377, 117, -979), (-120, 82, -757)],
    ('CRIMSON_ISLE', 'Pam'): [(-663, 102, -830), (-576, 111, -755), (-674, 102, -768), (-593, 107, -724), (-632, 100, -806)],
    ('CRIMSON_ISLE', 'Prie'): [(-562, 98, -688)],
    ('CRIMSON_ISLE', 'Queen Nyx'): [(-121, 82, -755)],
    ('CRIMSON_ISLE', 'Rescue Recruiter'): [(-121, 92, -752), (-582, 100, -691)],
    ('CRIMSON_ISLE', 'Ugo'): [(-509, 98, -634), (-613, 107, -689), (-582, 100, -685), (-370, 117, -978), (-371, 113, -1037), (-588, 115, -689)],
    ('DEEP_CAVERNS', 'Lift Operator (Lapis Quarry)'): [(-29, 111, -428)],
    ('DEEP_CAVERNS', 'Lift Operator (Redstone Caverns)'): [(-29, 73, -428)],
    ('DEEP_CAVERNS', 'Lift Operator (Slimehill)'): [(-29, 41, -428)],
    ('SAFARI', 'Hunter Billy'): [(-146, 90, 72), (-111, 60, 36), (-122, 60, 12)],
    ('SAFARI', 'Hunter Dennis'): [(-118, 80, -38), (-105, 72, -38), (-106, 88, -7)],
    ('SAFARI', 'Hunter Harry'): [(38, 68, -18), (5, 69, -82), (0, 85, -61), (-21, 77, -49)],
    ('SAFARI', 'Hunter Jasper'): [(-100, 95, 19)],
    ('SAFARI', 'Hunter Lennard'): [(-79, 66, -28), (5, 77, -61), (-14, 66, -18)],
    ('SAFARI', 'Hunter Luigi'): [(-131, 81, 35)],
    ('SAFARI', 'Hunter Reeves'): [(-105, 57, 62), (-131, 81, 35), (-141, 90, 69), (-154, 82, 57), (-113, 54, 81)],
    ('SAFARI', 'Huntress Alissa'): [(12, 80, 39), (28, 56, 47), (-95, 39, 77), (-56, 73, -80), (-126, 94, -46), (2, 77, -67), (25, 69, -61)],
    ('SAFARI', 'Huntress Melissa'): [(-19, 66, 13), (-5, 76, 51), (27, 67, 49)],
    ('WINTER', 'Jerry'): [(-34, 76, 77), (6, 76, 72), (-15, 76, 49), (18, 76, 31), (-12, 76, 13)],
}
# Places of one NPC closer than this are one.
SAME = 4.0


def plain(name):
    """As NpcList compares names."""
    return ' '.join(re.sub(r"[^a-z0-9 ]", ' ', re.sub(r"['.]", '', name.lower())).split())


def skyhanni_npcs(repo):
    folder = os.path.join(repo, 'constants/island_graphs')
    for file_name in sorted(os.listdir(folder)):
        graph = os.path.splitext(file_name)[0]
        if graph in LEFT_OUT:
            continue
        island = GRAPHS.get(graph, graph)
        with open(os.path.join(folder, file_name), encoding='utf-8') as file:
            nodes = json.load(file)
        for node in nodes.values():
            if 'npc' in (node.get('Tags') or []):
                label = node['Name'].strip()
                yield island, label, tuple(math.floor(float(value)) for value in node['Position'].split(':'))


def neu_npcs(repo):
    wanted = {(mode, name): island for island, (mode, names) in FROM_NEU.items() for name in names}
    folder = os.path.join(repo, 'items')
    for file_name in sorted(os.listdir(folder)):
        if not file_name.endswith('_NPC.json'):
            continue
        with open(os.path.join(folder, file_name), encoding='utf-8') as file:
            item = json.load(file)
        name = re.sub('§.', '', item['displayname']).replace('(NPC)', '').strip()
        island = wanted.pop((item.get('island'), name), None)
        if island:
            yield island, name, (int(item['x']), int(item['y']), int(item['z']))
    if wanted:
        sys.exit(f'NEU has no place for {sorted(name for _, name in wanted)}')


def build(skyhanni, neu):
    npcs, labels = {}, set()
    places = list(skyhanni)
    known = {(island, RENAMED.get((island, label), label)) for island, label, _ in places}
    for island, name, _ in neu:
        if (island, name) in known:
            print(f'{name} ({island}): SkyHanni has it too, FROM_NEU no longer needs it')
    places += neu
    places += [(island, name, at) for (island, name), spots in FROM_WIKI.items() for at in spots]
    # Of two labels in one place the right name's counts.
    for island, label, at in sorted(places, key=lambda place: place[:2] in RENAMED):
        labels.add((island, label))
        name = RENAMED.get((island, label), label)
        npc = npcs.setdefault((island, name), {'name': name, 'island': island, 'at': [], 'also': []})
        if all(math.dist(at, other) >= SAME for other in npc['at']):
            npc['at'].append(at)
        # Without what is in brackets it is recognised anyway.
        for other in [label, *ALSO.get((island, name), [])]:
            if plain(other) not in {plain(known) for known in [name, name.split('(')[0], *npc['also']]}:
                npc['also'].append(other)
    unused = {key for key in RENAMED if key not in labels} | {key for key in ALSO if key not in npcs}
    if unused:
        sys.exit(f'not in the graphs any more: {sorted(unused)}')
    return [{key: value for key, value in npc.items() if value} for _, npc in sorted(npcs.items(), key=lambda entry: (entry[0][0], entry[0][1].lower()))]


def text(npcs):
    lines = ',\n'.join('\t\t' + json.dumps(npc, ensure_ascii=True) for npc in npcs)
    return f'{{\n\t"format": 1,\n\t"npcs": [\n{lines}\n\t]\n}}\n'


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    parser.add_argument('skyhanni', help='a checkout of SkyHanni-REPO')
    parser.add_argument('neu', help='a checkout of NotEnoughUpdates-REPO')
    parser.add_argument('--check', action='store_true', help='compare only')
    args = parser.parse_args()
    npcs = build(skyhanni_npcs(args.skyhanni), list(neu_npcs(args.neu)))
    print(f"{len(npcs)} NPCs on {len({npc['island'] for npc in npcs})} islands, {sum(len(npc['at']) for npc in npcs)} places")
    result = text(npcs)
    if args.check:
        current = ''
        if os.path.exists(FILE):
            with open(FILE, encoding='utf-8') as file:
                current = file.read()
        if result != current:
            sys.exit(f'{FILE} is out of date')
        return
    with open(FILE, 'w', encoding='utf-8') as file:
        file.write(result)


if __name__ == '__main__':
    main()
