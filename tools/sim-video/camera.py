"""Where the camera stands: behind and above the player, higher or to the side before a wall gets in between. Where a building or a
cave leaves no room for that, it is cut open: the roof comes off a passage, a climb is shown from outside through the missing wall.
What is cut away follows from the walk itself. The game only pulls the camera in at what is still in the way (SimVideo)."""
import math

import numpy

from trips import TICKS

BLOCKS, PIVOT, PITCH = 7.5, 2.1, 27.0  # as in SimVideo
SIDES = numpy.arange(-150.0, 151.0, 15.0)
PITCHES = numpy.array([-8.0, 3.0, 15.0, 27.0, 37.0, 47.0, 57.0, 67.0])  # the low ones for passages with a low ceiling
STRIDE = 3  # ticks between two choices; at most one step to the side and one up or down from each to the next
SMOOTH = 5.0  # ticks
# Seen through or gone past, as in the game's own test.
OPEN = ("fire", "lava", "grass", "bush", "carpet", "snow")

NARROW = 3.5  # blocks behind the player: closer shows only his back
CLOSED, APART = 2 * TICKS, 3 * TICKS  # shorter is not worth a cut; closer together is one
BACK, UP, TILT = 10.0, 2.2, 9.0  # of the camera outside
HEADROOM = 9  # blocks taken off above a passage
HIDDEN = 5000  # blocks cut away are as bad as all of the way hidden
WIDE, HIGH = 1.25, 0.7  # of a picture, per block in front of the camera


class Cut:
    """From tick `first` to `last` the blocks `gone` are not there. With `yaw` the camera stands outside at `places`, else it stays behind."""

    def __init__(self, first, last, gone, yaw=None, places=None):
        self.first, self.last, self.gone, self.yaw, self.places = first, last, gone, yaw, places

    def runs(self, terrain):
        """The blocks as rows along x: (x, y, z, x)."""
        filled = self.gone & (terrain.blocks != 0)
        ys, zs, xs = numpy.nonzero(filled & ~numpy.pad(filled, ((0, 0), (0, 0), (1, 0)))[:, :, :-1])
        ends = numpy.nonzero(filled & ~numpy.pad(filled, ((0, 0), (0, 0), (0, 1)))[:, :, 1:])[2]
        return [(x + terrain.x0, y, z + terrain.z0, end + terrain.x0) for x, y, z, end in zip(xs.tolist(), ys.tolist(), zs.tolist(), ends.tolist())]


class Camera:
    def __init__(self, terrain, trip):
        self.terrain, self.trip = terrain, trip
        self.solid = (~terrain.thin & ~numpy.array([any(word in name for word in OPEN) for name in terrain.names]))[terrain.blocks]
        self.fire = numpy.array(["fire" in name for name in terrain.names])[terrain.blocks]
        self.cuts = []
        self.plan()
        for first, last in self.closed():
            points = [row["at"] for row in trip.rows[first:last + 1]]
            low, high = numpy.min(points, 0), numpy.max(points, 0)
            climb = high[1] - low[1] > 8 and high[1] - low[1] > 0.4 * math.hypot(high[0] - low[0], high[2] - low[2])
            self.cuts.append(self.outside(first, last) if climb else Cut(first, last, self.roof(first, last)))
        if any(cut.yaw is None for cut in self.cuts):
            self.plan()
            # Low and winding: without its roof it is still too narrow.
            self.cuts = [cut if cut.yaw is not None or numpy.mean(self.room[cut.first:cut.last + 1] < NARROW) < 0.4 else self.outside(cut.first, cut.last) for cut in self.cuts]

    def cut(self, tick):
        """Number and cut at a tick; the numbers start at 1."""
        return next(((n, cut) for n, cut in enumerate(self.cuts, 1) if cut.first <= tick < cut.last + 1), (0, None))

    def at(self, tick):
        """Yaw, pitch, number of the cut and, from outside, where the camera stands."""
        i = int(tick)
        number, cut = self.cut(tick)
        mix = lambda values, i: float(values[i] + (values[min(i + 1, len(values) - 1)] - values[i]) * (tick - int(tick)))
        if cut and cut.yaw is not None:
            return cut.yaw, TILT, number, tuple(mix(cut.places[:, n], i - cut.first) for n in range(3))
        return mix(self.yaws, i), mix(self.pitches, i), number, None

    def closed(self):
        """Where the camera behind has no room, as (first, last) ticks."""
        spans = []
        for i in numpy.nonzero(self.room < NARROW)[0].tolist():
            if spans and i - spans[-1][1] <= APART:
                spans[-1][1] = i
            else:
                spans.append([i, i])
        return [(first, last) for first, last in spans if last - first >= CLOSED and numpy.mean(self.room[first:last + 1] < NARROW) > 0.4]

    def walked(self, first, last):
        """Every place of the span once, half a block apart, and whether he stood there."""
        kept = []
        for row in self.trip.rows[first:last + 1]:
            if not kept or math.dist(kept[-1][0], row["at"]) >= 0.5:
                kept.append((row["at"], row["ground"]))
        return kept

    def box(self, gone, low, high):
        """Marks whole blocks from `low` to `high` (x, y, z)."""
        origin = (self.terrain.x0, 0, self.terrain.z0)
        a, b = ([math.floor(value) - start for value, start in zip(corner, origin)] for corner in (low, high))
        gone[max(0, a[1]):max(0, b[1] + 1), max(0, a[2]):max(0, b[2] + 1), max(0, a[0]):max(0, b[0] + 1)] = True

    def standing(self, gone, points):
        """What he stands on and climbs stays."""
        keep = numpy.zeros_like(gone)
        for (x, y, z), ground in points:
            wide = 1.0 if ground else 0.0
            self.box(keep, (x - wide, y - 1.01, z - wide), (x + wide, y - 0.01, z + wide))
            self.box(keep, (x, y, z), (x, y, z))
        return gone & ~keep

    def roof(self, first, last):
        gone, points = numpy.zeros_like(self.solid), self.walked(first, last)
        for (x, y, z), _ in points:
            for k in range(HEADROOM):
                wide = min(7.0, HEADROOM - k + 1.0)
                self.box(gone, (x - wide, y + 2.2 + k, z - wide), (x + wide, y + 2.2 + k, z + wide))
        return self.standing(gone, points)

    def outside(self, first, last):
        """A look from north, east, south or west through the missing wall: from where the least has to go."""
        points, best = self.walked(first, last), None
        for yaw in (0.0, 90.0, 180.0, 270.0):
            look = (-round(math.sin(math.radians(yaw))), round(math.cos(math.radians(yaw))))
            gone = numpy.zeros_like(self.solid)
            for (x, y, z), _ in points:
                for k in range(1, int(BACK) + 1):
                    wide, high = min(9.0, WIDE * (BACK - k) + 1.5), min(7.0, HIGH * (BACK - k) + 3.0)
                    cx, cz = x - look[0] * k, z - look[1] * k
                    self.box(gone, (cx - wide * abs(look[1]), y, cz - wide * abs(look[0])), (cx + wide * abs(look[1]), y + high, cz + wide * abs(look[0])))
            gone = self.standing(gone, points)
            depth = [x * look[0] + z * look[1] for (x, _, z), _ in points]
            cost = int((gone & self.solid).sum()) + 150 * (max(depth) - min(depth)) + HIDDEN * self.hidden(gone, points, look)
            if best is None or cost < best[0]:
                best = cost, yaw, look, gone
        _, yaw, look, gone = best
        at = numpy.array([row["at"] for row in self.trip.rows[first:last + 1]])
        places = numpy.stack([smooth(at[:, n], 12.0) for n in range(3)], 1) + numpy.array((-look[0] * BACK, 1.0 + UP, -look[1] * BACK))
        return Cut(first, last, gone, yaw, places)

    def hidden(self, gone, points, look):
        """The share of the way that something still stands in front of."""
        body = numpy.array([(x, y + high, z) for (x, y, z), _ in points for high in (0.5, 1.5)])
        shares = numpy.linspace(0.0, 1.0, 41)[None, :, None]
        spots = numpy.floor(body[:, None, :] + (numpy.array((-look[0] * BACK, 1.0 + UP, -look[1] * BACK)) - (0, 1.0, 0)) * shares).astype(int)
        own = (spots == spots[:, :1]).all(-1)
        index = numpy.clip(spots[..., 1], 0, 255), spots[..., 2] - self.terrain.z0, spots[..., 0] - self.terrain.x0
        return float((self.solid[index] & ~gone[index] & ~own).any(-1).mean())

    def free(self, tick, yaw, pitches):
        """Free blocks between head and camera, for yaws x pitches."""
        terrain, (_, cut), at = self.terrain, self.cut(tick), numpy.array(self.trip.rows[tick]["at"])
        yaws, tilts = numpy.radians(numpy.atleast_1d(yaw))[:, None], numpy.radians(numpy.atleast_1d(pitches))[None, :]
        back = numpy.stack(numpy.broadcast_arrays(numpy.sin(yaws) * numpy.cos(tilts), numpy.sin(tilts), -numpy.cos(yaws) * numpy.cos(tilts)), -1)
        head, end = at + (0, 1.62, 0), at + (0, PIVOT, 0) + back * BLOCKS
        shares = numpy.linspace(0.0, 1.0, 38)
        result = numpy.full(back.shape[:2], BLOCKS)
        for corner in range(8):  # further out than the game's: the steps along a ray are coarse
            shift = numpy.array([(corner >> n & 1) * 0.4 - 0.2 for n in range(3)])
            spots = numpy.floor(head + shift + (end - head)[:, :, None, :] * shares[:, None]).astype(int)
            index = numpy.clip(spots[..., 1], 0, 255), spots[..., 2] - terrain.z0, spots[..., 0] - terrain.x0
            # The game's own test looks through fire: not into it with the camera.
            hit = self.solid[index] | self.fire[index] & (shares > 0.6)
            if cut:
                hit = hit & ~cut.gone[index]
            first = numpy.where(hit.any(-1), hit.argmax(-1), len(shares) - 1)
            result = numpy.minimum(result, shares[first] * BLOCKS)
        return result

    def plan(self):
        """The camera's yaw and pitch at every tick: the cheapest way through all choices, then smoothed; `room` is what is then free."""
        trip = self.trip
        count = len(trip.rows)
        ticks = list(range(0, count, STRIDE)) + ([count - 1] if (count - 1) % STRIDE else [])
        place = numpy.abs(SIDES)[:, None] / 45.0 * 0.6 + numpy.abs(PITCHES - PITCH)[None, :] / 20.0 * 0.6
        near = [numpy.maximum(0.0, 6.0 - self.free(tick, trip.heading[tick] + SIDES, PITCHES)) for tick in ticks]
        steps = [(ds, dp) for ds in (-1, 0, 1) for dp in (-1, 0, 1)]
        total, back = None, []
        for n in range(len(ticks)):
            # Early and a little longer than needed: the smoothing takes from both ends.
            lost = numpy.max(near[max(0, n - 1):n + 2], 0)
            cost = place + lost * 0.8 + numpy.maximum(0.0, lost - 3.5) * 3.0
            if total is None:
                total = cost
                continue
            framed = numpy.pad(total, 1, constant_values=numpy.inf)
            choices = numpy.stack([framed[1 - ds:framed.shape[0] - 1 - ds, 1 - dp:framed.shape[1] - 1 - dp] + 0.35 * (abs(ds) + abs(dp)) for ds, dp in steps])
            chosen = choices.argmin(0)
            total = choices.min(0) + cost
            back.append(chosen)
        spot = numpy.unravel_index(total.argmin(), total.shape)
        way = [spot]
        for chosen in back[::-1]:
            ds, dp = steps[chosen[spot]]
            spot = (spot[0] - ds, spot[1] - dp)
            way.append(spot)
        way.reverse()
        self.yaws = numpy.array(trip.heading) + smooth(numpy.interp(range(count), ticks, [SIDES[s] for s, _ in way]), SMOOTH)
        self.pitches = smooth(numpy.interp(range(count), ticks, [PITCHES[p] for _, p in way]), SMOOTH)
        self.room = numpy.array([self.free(tick, self.yaws[tick], self.pitches[tick])[0, 0] for tick in range(count)])


def smooth(values, width):
    reach = int(width * 3)
    weights = numpy.exp(-(numpy.arange(-reach, reach + 1) / width) ** 2 / 2)
    return numpy.convolve(numpy.pad(values, reach, mode="edge"), weights / weights.sum(), "valid")
