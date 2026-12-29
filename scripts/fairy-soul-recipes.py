#!/usr/bin/env python3
"""How to get to the Fairy Souls the Traveler finds no way to by itself (SoulRecipes), from the recipes worked out offline and SkyHanni-REPO.

    python3 -I scripts/fairy-soul-recipes.py RECIPES_JSON SKYHANNI_REPO [--check]

RECIPES_JSON is data/research/auto-fairy-souls/recipes/recipes.json (kept on netcup, not in this repository). Taken from it are the souls
that rest on SkyHanni's way: those without a way on the stored map (`only`: there the usual way is not even tried) and those the map does
not have at all. The way itself is SkyHanni's graph's, from where the island is entered to the soul. And those behind water or down a
ledge (`only` as well): there the body goes by itself from a cell the Traveler reaches, one `move` (feet, not a cell) after the other. A
recipe with a word the mod does not know yet (WORDS) stays out, and the bot goes to that soul as to any other.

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
KINDS = ('graph', 'water', 'drop')
# Those of them that start where the Traveler gets to by itself, without SkyHanni's way.
OWN_WAY = ('water', 'drop')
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
    wanted = [(recipe, True) for recipe in recipes['souls'] if recipe['kind'] in KINDS] + [(recipe, False) for recipe in recipes['withoutTerrain']]
    for recipe, only in wanted:
        soul = souls.get(recipe['id']) or sys.exit(f"{recipe['id']} is not in the list")
        unknown = sorted({step['do'] for step in recipe.get('steps', [])} - WORDS)
        if unknown:
            print(f"{recipe['id']} stays out: the mod does not know {', '.join(unknown)} yet")
            continue
        along = [] if recipe.get('kind') in OWN_WAY else [{'along': way(repo, soul)}]
        lines.append({'id': recipe['id'], **({'only': True} if only else {}), 'steps': along + steps(recipe)})
    others = sorted({recipe['kind'] for recipe in recipes['souls']} - set(KINDS))
    print(f"{sum(recipe['kind'] in others for recipe in recipes['souls'])} more are of a kind not taken yet: {', '.join(others)}")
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
