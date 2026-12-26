"""Where the camera behind the player hangs: behind and above, but higher or to the side before a wall or a stair gets in between.
The game itself only pulls it in at what is still in the way (SimVideo)."""

import numpy


BLOCKS, PIVOT, PITCH = 7.5, 2.1, 27.0  # as in SimVideo
SIDES = numpy.arange(-150.0, 151.0, 15.0)
PITCHES = numpy.array([-8.0, 3.0, 15.0, 27.0, 37.0, 47.0, 57.0, 67.0])  # the low ones for passages with a low ceiling
STRIDE = 3  # ticks between two choices; at most one step to the side and one up or down from each to the next
SMOOTH = 5.0  # ticks
# Seen through or gone past, as in the game's own test.
OPEN = ("fire", "lava", "grass", "bush", "carpet", "snow")


def free(terrain, at, yaw, pitches):
    """Free blocks between head and camera, for yaws x pitches."""
    solid = ~terrain.thin & ~numpy.array([any(word in name for word in OPEN) for name in terrain.names])
    yaws, tilts = numpy.radians(numpy.atleast_1d(yaw))[:, None], numpy.radians(numpy.atleast_1d(pitches))[None, :]
    back = numpy.stack(numpy.broadcast_arrays(numpy.sin(yaws) * numpy.cos(tilts), numpy.sin(tilts), -numpy.cos(yaws) * numpy.cos(tilts)), -1)
    head, end = numpy.array(at) + (0, 1.62, 0), numpy.array(at) + (0, PIVOT, 0) + back * BLOCKS
    shares = numpy.linspace(0.0, 1.0, 38)
    result = numpy.full(back.shape[:2], BLOCKS)
    for corner in range(8):
        shift = numpy.array([(corner >> n & 1) * 0.4 - 0.2 for n in range(3)])
        spots = numpy.floor(head + shift + (end - head)[:, :, None, :] * shares[:, None]).astype(int)
        blocks = terrain.blocks[numpy.clip(spots[..., 1], 0, 255), spots[..., 2] - terrain.z0, spots[..., 0] - terrain.x0]
        hit = solid[blocks]
        first = numpy.where(hit.any(-1), hit.argmax(-1), len(shares) - 1)
        result = numpy.minimum(result, shares[first] * BLOCKS)
    return result


def plan(terrain, trip):
    """The camera's yaw and pitch at every tick: the cheapest way through all choices, then smoothed."""
    count = len(trip.rows)
    ticks = list(range(0, count, STRIDE)) + ([count - 1] if (count - 1) % STRIDE else [])
    place = numpy.abs(SIDES)[:, None] / 45.0 * 0.6 + numpy.abs(PITCHES - PITCH)[None, :] / 20.0 * 0.6
    total, back = None, []
    near = [numpy.maximum(0.0, 6.0 - free(terrain, trip.rows[tick]["at"], trip.heading[tick] + SIDES, PITCHES)) for tick in ticks]
    for n in range(len(ticks)):
        # Early and a little longer than needed: the smoothing takes from both ends.
        lost = numpy.max(near[max(0, n - 1):n + 2], 0)
        cost = place + lost * 0.8 + numpy.maximum(0.0, lost - 3.5) * 3.0
        if total is None:
            total = cost
            continue
        best, origin = numpy.full(cost.shape, numpy.inf), numpy.zeros(cost.shape + (2,), int)
        for ds in (-1, 0, 1):
            for dp in (-1, 0, 1):
                for s in range(max(0, -ds), min(len(SIDES), len(SIDES) - ds)):
                    for p in range(max(0, -dp), min(len(PITCHES), len(PITCHES) - dp)):
                        value = total[s, p] + 0.35 * (abs(ds) + abs(dp))
                        if value < best[s + ds, p + dp]:
                            best[s + ds, p + dp], origin[s + ds, p + dp] = value, (s, p)
        total = best + cost
        back.append(origin)
    chosen = [numpy.unravel_index(total.argmin(), total.shape)]
    for origin in back[::-1]:
        chosen.append(tuple(origin[chosen[-1]]))
    chosen.reverse()
    sides = numpy.interp(range(count), ticks, [SIDES[s] for s, _ in chosen])
    pitches = numpy.interp(range(count), ticks, [PITCHES[p] for _, p in chosen])
    reach = int(SMOOTH * 3)
    weights = numpy.exp(-(numpy.arange(-reach, reach + 1) / SMOOTH) ** 2 / 2)
    smooth = lambda values: numpy.convolve(numpy.pad(values, reach, mode="edge"), weights / weights.sum(), "valid")
    return [float(h + s) for h, s in zip(trip.heading, smooth(sides))], [float(p) for p in smooth(pitches)]


def report(terrain, trip, yaws, pitches):
    """Free blocks per tick with the camera as planned."""
    return [float(free(terrain, row["at"], yaw, pitch)[0, 0]) for row, yaw, pitch in zip(trip.rows, yaws, pitches)]
