#!/usr/bin/env python3
"""How to get to the Fairy Souls the Traveler finds no way to by itself (SoulRecipes), from the recipes worked out offline and SkyHanni-REPO.

    python3 -I scripts/fairy-soul-recipes.py RECIPES_JSON SKYHANNI_REPO [--check]

RECIPES_JSON is data/research/auto-fairy-souls/recipes/recipes.json (kept on netcup, not in this repository). Taken from it are the souls
that rest on SkyHanni's way: those without a way on the stored map (`only`: there the usual way is not even tried) and those the map does
not have at all. The way itself is SkyHanni's graph's, from where the island is entered to the soul. A recipe with a word the mod does not
know yet (WORDS) stays out, and the bot goes to that soul as to any other.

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

# The steps SoulRecipes knows. `along` is SkyHanni's way and comes first; the recipes only name what comes after it.
WORDS = {'go'}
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


def build(recipes, souls, repo):
    lines = []
    wanted = [(recipe, True) for recipe in recipes['souls'] if recipe['kind'] == 'graph'] + [(recipe, False) for recipe in recipes['withoutTerrain']]
    for recipe, only in wanted:
        soul = souls.get(recipe['id']) or sys.exit(f"{recipe['id']} is not in the list")
        steps = recipe.get('steps', [])
        unknown = sorted({step['do'] for step in steps} - WORDS)
        if unknown:
            print(f"{recipe['id']} stays out: the mod does not know {', '.join(unknown)} yet")
            continue
        lines.append({'id': recipe['id'], **({'only': True} if only else {}), 'steps': [{'along': way(repo, soul)}, *({step['do']: step['to']} for step in steps)]})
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
