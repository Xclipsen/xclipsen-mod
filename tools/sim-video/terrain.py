"""The recorded terrain around a walk, and a map of it from the top."""
import json
import math

import numpy

MARGIN = 48
HEIGHT = 256
AIR = ("air", "cave_air", "void_air", "void", "light")
BARRIER = "barrier"  # not to be seen, but he stands on it
# First match wins; anything else is stone.
COLORS = [("lava", (255, 122, 24)), ("fire", (255, 190, 60)), ("magma", (190, 74, 28)), ("water", (60, 110, 200)), ("crimson", (134, 38, 48)),
          ("nether_wart", (150, 20, 26)), ("shroomlight", (240, 160, 90)), ("glowstone", (240, 200, 120)), ("netherrack", (112, 50, 50)),
          ("red_nether", (92, 20, 24)), ("nether_brick", (66, 34, 40)), ("soul", (86, 66, 54)), ("basalt", (84, 84, 92)), ("blackstone", (58, 52, 62)),
          ("obsidian", (38, 28, 58)), ("deepslate", (78, 78, 84)), ("coal", (40, 40, 44)), ("sandstone", (200, 178, 124)), ("sand", (206, 190, 146)),
          ("quartz", (226, 220, 212)), ("gold", (232, 190, 60)), ("terracotta", (150, 96, 68)), ("mycelium", (120, 104, 116)), ("warped", (32, 118, 112)),
          ("red_", (150, 40, 38)), ("orange", (214, 118, 36)), ("yellow", (222, 186, 60)), ("gray", (100, 104, 110)), ("black", (36, 36, 42)),
          ("white", (214, 216, 220)), ("planks", (150, 116, 72)), ("log", (110, 84, 54)), ("wood", (110, 84, 54)), ("glass", (160, 170, 180)),
          ("grass", (100, 140, 70)), ("leaves", (80, 120, 60)), ("dirt", (124, 90, 62)), ("snow", (235, 240, 245)), ("ice", (150, 190, 240))]
STONE = (118, 116, 118)
# Nothing to stand on: the map looks through it.
THIN = ("_fence", "chain", "vines", "_roots", "fungus", "torch", "button", "lever", "sign", "banner", "carpet", "head", "skull", "bars")


class Terrain:
    """Blocks around [points] (x, y, z) of a flat island (`<key>.bin` and `<key>.json`, written by CrossMap of the offline walks)."""

    def __init__(self, island, points):
        meta = json.load(open(island + ".json", encoding="utf-8"))
        flat = numpy.memmap(island + ".bin", "<u2", "r", shape=tuple(meta["shape"]))
        xs, zs = [p[0] for p in points], [p[2] for p in points]
        self.x0, self.z0 = (math.floor(min(v)) - MARGIN for v in (xs, zs))
        width, depth = (math.floor(max(v)) + MARGIN + 1 - low for v, low in ((xs, self.x0), (zs, self.z0)))
        self.blocks = numpy.zeros((HEIGHT, depth, width), numpy.uint16)
        mine, theirs = [], []
        for low, size, start, count in ((0, HEIGHT, meta["y0"], flat.shape[0]), (self.z0, depth, meta["z0"], flat.shape[1]), (self.x0, width, meta["x0"], flat.shape[2])):
            a, b = max(low, start), max(max(low, start), min(low + size, start + count))
            mine.append(slice(a - low, b - low)), theirs.append(slice(a - start, b - start))
        self.names, index, ids = ["air", BARRIER], {name: 0 for name in AIR} | {BARRIER: 1}, []
        for state in meta["names"]:
            name = state.split("[")[0]
            if name not in index:
                index[name] = len(self.names)
                self.names.append(name)
            ids.append(index[name])
        self.blocks[tuple(mine)] = numpy.array(ids, numpy.uint16)[flat[tuple(theirs)]]
        self.palette = numpy.array([next((c for word, c in COLORS if word in name), STONE) for name in self.names], numpy.float32)
        self.thin = numpy.array([name in (*AIR, BARRIER) or any(word in name for word in THIN) for name in self.names])

    def at(self, x, y, z):
        return self.names[self.blocks[math.floor(y), math.floor(z) - self.z0, math.floor(x) - self.x0]]

    def map(self, points):
        """An RGB picture, one pixel per block: every column from the height of the walk nearest to it (+3) down, so roofs
        and bridges above the way are cut off. Darker is lower than the way, the edges of the heights are shaded; rock that
        goes on above the cut is a wall and nearly black."""
        depth, width = self.blocks.shape[1:]
        # The height of the nearest point, spread outwards from the walk ring by ring.
        height = numpy.full((depth, width), -1, numpy.int32)
        for x, y, z in points:
            cell = (math.floor(z) - self.z0, math.floor(x) - self.x0)
            height[cell] = max(height[cell], math.floor(y + 0.01))
        while (height < 0).any():
            grown = height.copy()
            for dz, dx in ((0, 1), (0, -1), (1, 0), (-1, 0)):
                moved = numpy.full_like(height, -1)
                moved[max(dz, 0):depth + min(dz, 0), max(dx, 0):width + min(dx, 0)] = height[max(-dz, 0):depth - max(dz, 0), max(-dx, 0):width - max(dx, 0)]
                grown = numpy.where(grown < 0, moved, grown)
            height = grown
        ys = numpy.arange(HEIGHT)[:, None, None]
        solid = ~self.thin[self.blocks] & (ys <= height[None] + 3)
        top = numpy.where(solid.any(0), HEIGHT - 1 - solid[::-1].argmax(0), 0)
        ids = numpy.take_along_axis(self.blocks, top[None], 0)[0]
        color = self.palette[ids]
        slope = numpy.zeros((depth, width), numpy.float32)
        slope[1:, 1:] = numpy.clip(top[1:, 1:] - top[:-1, :-1], -4, 4)
        shade = 1.0 + 0.09 * slope - numpy.clip((height - top) * 0.012, -0.08, 0.5)
        color = numpy.clip(color * shade[..., None], 0, 255)
        color = numpy.where((top == height + 3)[..., None], color * 0.38, color)
        color[~solid.any(0)] = (14, 14, 20)
        return color.astype(numpy.uint8)
