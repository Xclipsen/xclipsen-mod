#!/usr/bin/env python3
"""How to get to the Fairy Souls the Traveler finds no way to by itself (SoulRecipes), from the recipes worked out offline and SkyHanni-REPO.

    python3 -I scripts/fairy-soul-recipes.py RECIPES_JSON SKYHANNI_REPO [--check]

RECIPES_JSON is data/research/auto-fairy-souls/recipes/recipes.json (kept on netcup, not in this repository). Taken from it are the souls
that rest on SkyHanni's way: those without a way on the stored map (`only`: there the usual way is not even tried) and those the map does
not have at all. The way itself is SkyHanni's graph's, from where the island is entered to the soul. And those behind water or down a
ledge (`only` as well): there the body goes by itself from a cell the Traveler reaches, one `move` (feet, not a cell) after the other. And
some more that need a cell to go to first, or an `etherwarp` onto a named block (WAYS, `only` as well). And those behind blocks (`only`),
which `dig` breaks one after the other and `boom` blows open (DIGS). A recipe with a word the mod does not know yet (WORDS) stays out, and
the bot goes to that soul as to any other.

--check writes nothing and fails when the bundled file is not what the two inputs give. Both are untrusted input, hence -I. After an update
put the revision into src/main/resources/assets/xclipsen/licenses.
"""
import argparse
import heapq
import json
import math
import os
import sys

DATA = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'src/main/resources/assets/xclipsen/data')
FILE = os.path.join(DATA, 'fairy-soul-recipes.json')

# The words of the recipes that can be told SoulRecipes. `along` is SkyHanni's way and comes first; the recipes only name what comes after it.
WORDS = {'go', 'walk', 'fall', 'sink', 'swim'}
# The kinds of recipes.json that are taken. The others need a word of their own first; docs/auto-fairy-souls.md lists them. Add the kind here with the word.
KINDS = ('graph', 'water', 'drop', 'dig', 'boom')
# Those of them that start where the Traveler gets to by itself, without SkyHanni's way.
OWN_WAY = ('water', 'drop', 'dig', 'boom')
# What the body does instead of going straight to a point of the recipes: around a bend they leave out, on to where the Traveler can take
# over again (with two blocks of air over the water), or to where nothing is between its eyes and the soul's head: Hypixel may take no other click.
BENDS = {
    ('galatea_-565_95_17', (-560.5, 93, 14.5)): [[-560.5, 92, 13.5], [-560.5, 93, 14.5], [-561.5, 93, 14.5]],
    ('the_farming_islands_138_72_-587', (137.5, 72, -588.5)): [[138.5, 86, -588.5], [137.5, 85, -588.5], [137.5, 71.3, -588.5]],
    ('the_farming_islands_193_66_-468', (192.5, 64, -467.5)): [[192.5, 64.6, -467.5]],
    ('torrhus_canyon_-618_125_179', (-624.5, 122, 186.5)): [[-635, 119, 190], [-631.5, 119.3, 189.6], [-629.6, 121.2, 188.4], [-629.4, 122.4, 185.9], [-624.5, 122, 186.5]],
}
# Another cell for the Traveler to go to than the recipes say.
CELLS = {
    # Where SkyHanni's way ends: from the cell beside it a block hides the head.
    ('deep_caverns_-71_88_-422', (-72, 87, -423)): [-72, 88, -422],
    # A step farther on is the sheet of falling water, which carries up whoever slides into it.
    ('galatea_-737_101_-17', (-716, 93, -12)): [-716, 93, -14],
    # On land, not at the top of the waterfall: past that is the void.
    ('the_farming_islands_138_72_-587', (137, 85, -589)): [139, 89, -589],
}
# All steps, after SkyHanni's way for the kind `graph`, in place of those of the recipes (or without any): tried out on the stored map with the
# bot's own classes. The Traveler may stop beside the cell of a `go`, also a block higher on its rim: where the first `move` does not lead on
# from there, one into the cell comes before it.
WAYS = {
    # Through the open top of the shaft down its ladder. Its foot burns: off the last rung onto the floor behind the fire, and through the open door.
    'crimson_isle_-480_104_-593': [
        {'go': [-494, 149, -612]}, {'move': [-493.5, 110.1, -614.3]}, {'etherwarp': [-496, 108, -614]},
        {'go': [-477, 104, -605]}, {'move': [-476.5, 104, -604.5]}, {'move': [-476.4, 104, -603.5]}, {'move': [-476.4, 104, -600.5]}, {'go': [-479, 105, -594]},
    ],
    # A pillar with a fire beside the soul, where the Traveler does not land.
    'deep_caverns_-20_118_-438': [{'go': [-32, 109, -388]}, {'etherwarp': [-20, 117, -438]}],
    # Up the stream as far as nothing is over it: crouched there, the head is in free sight.
    'deep_caverns_-53_50_-456': [{'go': [-54, 50, -452]}, {'move': [-53.5, 50, -451.5]}, {'move': [-53.5, 49, -452.5]}, {'move': [-53.5, 49, -453.5]}],
    # The Traveler etherwarps up to the banner by itself, once it is in the cave under it.
    'dungeon_hub_-139_46_-1': [],
    # The same up to a leaf, and down a cliff: from here it finds them every time.
    'dwarven_mines_-139_220_-89': [{'go': [-128, 203, -63]}],
    'hub_-261_56_115': [{'go': [-264, 86, 121]}],
    # Down a hole with a ladder that begins under its rim; the second one ends at a pool.
    'the_farming_islands_387_78_-365': [{'go': [390, 85, -367]}, {'move': [390.5, 85, -366.5]}, {'move': [390.5, 78, -365.5]}, {'go': [389, 78, -366]}],
    'gold_mines_41_62_-330': [
        {'go': [54, 68, -318]}, {'move': [54.5, 68, -317.5]}, {'move': [54.5, 64, -318.5]},
        {'go': [43, 64, -327]}, {'move': [43.1, 64, -326.5]}, {'move': [42.5, 63, -326.5]}, {'move': [42.5, 63, -328.5]},
    ],
    # No /warp leads to their part of the island, but the Traveler gets there from the right one, and in the Park without a launch pad. So first
    # to where that lands: from any other part the bot takes it.
    'the_park_-339_99_67': [{'go': [-266, 79, -18]}, {'go': [-339, 100, 66]}],
    'the_park_-434_121_56': [{'go': [-467, 121, -34]}, {'go': [-434, 122, 55]}],
    'the_park_-465_108_-105': [{'go': [-467, 121, -34]}, {'go': [-465, 108, -105]}],
    'deep_caverns_-48_202_-463': [{'go': [-28, 109, -387]}, {'go': [-48, 203, -463]}],
    # Down with the end of the river. From /warp howl, which is for this part, no way leads there: so to the rim, which is just outside of it.
    'the_park_-370_89_-44': [
        {'go': [-266, 79, -18]}, {'go': [-367, 99, -48]}, {'move': [-366.5, 99, -47.5]}, {'move': [-368.5, 96, -47.5]}, {'move': [-368.5, 95, -46.5]}, {'move': [-367.5, 95, -46.5]},
        {'move': [-367.5, 95, -45.5]}, {'move': [-367.5, 88.3, -45.5]}, {'move': [-368.5, 88, -45.5]}, {'go': [-369, 88, -46]},
    ],
    # Beside it in the pond, in from its rim.
    'spider_den_-301_92_-171': [{'go': [-302, 94, -171]}, {'move': [-301.6, 94.3, -170.5]}, {'move': [-302.5, 92.3, -170.5]}],
}
# The Traveler gets there by itself by now: by etherwarp onto the very block that recipes.json names.
NEED_NOTHING = {'galatea_-620_66_32', 'dungeon_hub_-4_21_-17', 'torrhus_canyon_-554_94_256'}
# All steps to the souls behind blocks, in place of those of the recipes: worked out on the stored map so that each block is in sight and in
# reach from the cell before it, nothing is broken under the feet and nothing falls (from the top down), and in the end the soul's head is in
# free sight (DigGroundTest walks through them).
DIGS = {
    # Any place next to the leaves is as good; from this one the head is in sight past them.
    'hub_-207_100_66': [{'go': [-208, 99, 68]}, {'dig': [[-207, 100, 67]]}, {'go': [-208, 99, 68]}],
    # A heap of gravel in front of a hole one block high. Over it is stone.
    'spider_den_-180_68_-306': [
        {'go': [-180, 67, -302]},
        {'dig': [[-180, 70, -303], [-180, 69, -303], [-180, 68, -303], [-180, 67, -303], [-180, 68, -304], [-180, 68, -305]]},
        {'go': [-180, 67, -303]},
    ],
    # A barrel full of gravel. Straight down to the soul would be a shaft nobody gets out of, so there are stairs down beside it.
    'spider_den_-194_67_-323': [
        {'go': [-196, 70, -324]},
        {'dig': [[-195, 70, -324], [-195, 69, -324], [-194, 71, -324], [-194, 70, -324], [-194, 69, -324], [-194, 68, -324]]},
        {'go': [-194, 68, -324]},
        {'dig': [[-194, 71, -323], [-194, 70, -323], [-194, 69, -323], [-194, 68, -323], [-194, 67, -323]]},
        {'go': [-194, 68, -324]},
    ],
    # The ice fills the tunnel. Straight through it, without a jump: over it is stone, and it grows back behind.
    'dwarven_mines_111_160_412': [
        {'go': [111, 163, 403]},
        {'dig': [[111, 164, 404], [111, 163, 404], [111, 164, 405], [111, 163, 405], [111, 164, 406], [111, 163, 406], [111, 163, 407]]},
        {'go': [110, 160, 411]},
    ],
    # Through the ice of the lake beside the feet, down to the wall and through that on the same breath. No one says what breaks it.
    'dwarven_mines_-19_121_397': [
        {'go': [-6, 132, 391]}, {'dig': [[-7, 131, 391]]}, {'move': [-6.5, 124, 391.5]},
        {'dig': [[-9, 125, 391], [-9, 124, 391], [-10, 125, 391], [-10, 124, 391]]}, {'move': [-10.5, 123, 391.5]}, {'go': [-20, 120, 396]},
    ],
    # The gap behind the leaves is one and a half blocks high: crouched as far into it as the stairs over it let the body, the point being
    # beyond them. Only from there the head is in sight.
    'the_park_-458_118_-85': [{'go': [-460, 119, -83]}, {'dig': [[-459, 119, -83]]}, {'go': [-459, 119, -83]}, {'move': [-458.5, 119, -83.65]}],
    # A guess: the map is solid there. SkyHanni's place for it is inside a patch of other blocks than those around it, the wall most likely.
    'the_park_-475_100_-65': [{'go': [-472, 101, -66]}, {'boom': [-474, 101, -66]}, {'go': [-475, 101, -66]}],
}
OWN_STEPS = WAYS | DIGS
# A node of the graph so near to a soul's listed `near` is that soul's.
NODE = 1.0


def graph(repo, island):
    with open(os.path.join(repo, 'constants/island_graphs', island + '.json'), encoding='utf-8') as file:
        nodes = json.load(file)
    places = {name: tuple(math.floor(float(value)) for value in node['Position'].split(':')) for name, node in nodes.items()}
    # Where a player comes in: the island's /warp, or its spawn where it has none (Safari).
    starts = [name for name, node in nodes.items() if 'warp' in (node.get('Tags') or [])] or [name for name, node in nodes.items() if node.get('Name') == 'Spawn']
    if not starts:
        sys.exit(f'{island}: no place to start from')
    return nodes, places, starts


def way(repo, soul):
    """The shortest way of the graph from where the island is entered to the soul's node."""
    nodes, places, starts = graph(repo, soul['island'])
    ends = [name for name, node in nodes.items() if 'fairy_soul' in (node.get('Tags') or []) and math.dist(places[name], soul['near']) <= NODE]
    if len(ends) != 1:
        sys.exit(f"{soul['id']}: {len(ends)} nodes at {soul['near']}")
    costs, before = dict.fromkeys(starts, 0.0), {}
    queue = [(0.0, name) for name in starts]
    while queue:
        cost, name = heapq.heappop(queue)
        if cost > costs[name]:
            continue
        for other, length in (nodes[name].get('Neighbours') or {}).items():
            if other in places and cost + length < costs.get(other, math.inf):
                costs[other] = cost + length
                before[other] = name
                heapq.heappush(queue, (cost + length, other))
    if ends[0] not in costs:
        sys.exit(f"{soul['id']}: SkyHanni knows no way there")
    names = ends
    while names[-1] in before:
        names.append(before[names[-1]])
    return [list(places[name]) for name in reversed(names)]


def middle(cell):
    return [cell[0] + 0.5, cell[1], cell[2] + 0.5]


def steps(recipe):
    """The steps as SoulRecipes reads them."""
    if recipe['id'] in OWN_STEPS:
        return OWN_STEPS[recipe['id']]
    found = []
    for step in recipe.get('steps', []):
        if step['do'] == 'go':
            found.append({'go': CELLS.get((recipe['id'], tuple(step['to'])), step['to'])})
            continue
        to = middle(step['toCell']) if step['do'] == 'fall' else middle([step['column'][0], step['toY'], step['column'][1]]) if 'column' in step else step['to']
        found += [{'move': point} for point in BENDS.get((recipe['id'], tuple(to)), [to])]
    # In water the soul is clicked from where the last move ends; on the ground the place to do that is looked for from its cell.
    if found and 'move' in found[-1] and recipe['click']['how'] not in ('swim', 'wade'):
        found.append({'go': [math.floor(value) for value in found[-1]['move']]})
    return found


def build(recipes, souls, repo):
    lines = []
    wanted = [(recipe, True) for recipe in recipes['souls'] if recipe['kind'] in KINDS or recipe['id'] in WAYS] + [(recipe, False) for recipe in recipes['withoutTerrain']]
    wanted += [({'id': id, 'kind': 'own'}, True) for id in WAYS.keys() - {recipe['id'] for recipe in recipes['souls']}]
    for recipe, only in wanted:
        if recipe['id'] in NEED_NOTHING:
            continue
        soul = souls.get(recipe['id']) or sys.exit(f"{recipe['id']} is not in the list")
        unknown = sorted({step['do'] for step in recipe.get('steps', [])} - WORDS) if recipe['id'] not in OWN_STEPS else []
        if unknown:
            print(f"{recipe['id']} stays out: the mod does not know {', '.join(unknown)} yet")
            continue
        own = recipe.get('kind') in OWN_WAY or recipe['id'] in WAYS and recipe['kind'] != 'graph'
        along = [] if own else [{'along': way(repo, soul)}]
        lines.append({'id': recipe['id'], **({'only': True} if only else {}), 'steps': along + steps(recipe)})
    others = sorted({recipe['kind'] for recipe in recipes['souls']} - set(KINDS))
    print(f"{sum(recipe['kind'] in others and recipe['id'] not in OWN_STEPS.keys() | NEED_NOTHING for recipe in recipes['souls'])} more are of a kind not taken yet: {', '.join(others)}")
    return {'format': 1, 'recipes': sorted(lines, key=lambda line: line['id'])}


def text(data):
    lines = ',\n'.join('\t\t' + json.dumps(line, separators=(',', ':')) for line in data['recipes'])
    return f'{{\n\t"format": {data["format"]},\n\t"recipes": [\n{lines}\n\t]\n}}\n'


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    parser.add_argument('recipes', help='the recipes worked out offline (recipes.json)')
    parser.add_argument('skyhanni', help='a checkout of SkyHanni-REPO')
    parser.add_argument('--check', action='store_true', help='compare only')
    args = parser.parse_args()
    with open(args.recipes, encoding='utf-8') as file:
        recipes = json.load(file)
    with open(os.path.join(DATA, 'fairy-souls.json'), encoding='utf-8') as file:
        souls = {soul['id']: soul for soul in json.load(file)['souls']}
    data = build(recipes, souls, args.skyhanni)
    result = text(data)
    print(f"{len(data['recipes'])} recipes, {len(result) // 1024} KB")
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
