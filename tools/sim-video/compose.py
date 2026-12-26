"""Joins the drawn pictures to the video: compose.py <video.json> <shots.txt> <out.mp4>
Both views on top, below them a map of the whole way and what the player presses. German labels: the video is for la."""
import json
import math
import os
import re
import subprocess
import sys

import numpy
from PIL import Image, ImageDraw, ImageFont

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from shots import inside, pictures, span_of
from terrain import Terrain
from trips import JUMP, TICKS, Trip

W, H = 1920, 1080
VIEW = (960, 540)
MAP = (0, 544, 1180, 536)
TOP = 60  # of the map: its legend
SIDE = 520  # width of the building seen from the side, beside the map
PANEL = 1184
MEGABYTES = 23.5
BEFORE, AFTER = 1.1, 0.9  # seconds each trip stands still at its start and at its end
FADE = 0.15
MARK_TICKS = 16
BURNS = 160  # ticks after the last touch of fire
BACK, CARD, EDGE = (13, 13, 18), (23, 24, 32), (52, 54, 68)
WHITE, GRAY, DIM = (244, 245, 250), (168, 172, 188), (104, 108, 124)
YELLOW, VIOLET, RED, GREEN, BLUE, ORANGE = (255, 230, 0), (200, 100, 255), (255, 92, 92), (112, 226, 150), (110, 180, 255), (255, 166, 64)
FONTS = "/usr/share/fonts/truetype/dejavu/DejaVuSans"


def font(size, bold=False):
    return ImageFont.truetype(FONTS + ("-Bold" if bold else "") + ".ttf", size)


F = {name: font(size, bold) for name, size, bold in (
    ("title", 44, True), ("big", 50, True), ("mid", 27, True), ("text", 25, False), ("small", 21, False), ("key", 25, True), ("pill", 27, True), ("intro", 58, True))}


def number(value, digits=1):
    return f"{value:.{digits}f}".replace(".", ",")


def burning(terrain, at):
    """Fire or lava where the player stands."""
    names = {terrain.at(at[0] + dx, at[1] + dy, at[2] + dz) for dx in (-0.3, 0.3) for dz in (-0.3, 0.3) for dy in (0.01, 0.6)}
    return "Lava" if any("lava" in name for name in names) else "Feuer" if any("fire" in name for name in names) else None


def marks(trip, terrain):
    """What happened when, in a few words: (tick, text, color, ticks it stays in the picture)."""
    found, rows = [], trip.rows
    for tick, kind, text in trip.events:
        if kind == "WARPED":
            warp = dict(part.split("=", 1) for part in text.split() if "=" in part)
            if int(warp["land"]) >= 0:
                a, b = ([float(v) for v in warp[end].split(",")] for end in ("from", "to"))
                name = "Etherwarp" if warp["kind"] == "etherwarp" else "Warp"
                found.append((tick, f"{name} {math.dist(a, b):.0f} Blöcke", VIOLET))
            else:
                found.append((tick, "Warp ging nicht", RED))
        elif kind == "EVENT" and re.match(r"(WARP|AOTV) cancelled missed", text):
            found.append((tick, "Warp verpasst, zu weit gelaufen", RED))
        elif kind == "EVENT" and re.match(r"(WARP|AOTV) cancelled", text):
            found.append((tick, "Warp abgebrochen", RED))
        elif kind == "EVENT" and re.match(r"(WARP|AOTV) elsewhere", text):
            found.append((tick, "Warp landet daneben", RED))
        elif kind == "EVENT" and text.startswith("REPLAN") and tick > 2 and "elsewhere" not in text and "leap failed" not in text:
            found.append((tick, "plant neu", ORANGE))
        elif kind == "EVENT" and text.startswith("STALL"):
            found.append((tick, "hängt fest", RED))
        elif kind == "EVENT" and (match := re.match(r"CLIMB start (-?\d+),(-?\d+),(-?\d+)", text)):
            rise = int(match[2]) - rows[min(len(rows) - 1, tick)]["at"][1]
            found.append((tick, f"Leiter {'hoch' if rise > 0 else 'runter'}, {abs(rise):.0f} Blöcke", BLUE))
        elif kind == "EVENT" and text.startswith("CLIMB failed"):
            found.append((tick, "Leiter klappt nicht", RED))
        elif kind == "EVENT" and text.startswith("LEAP start"):
            found.append((tick, "will springen", BLUE))
        elif kind == "EVENT" and text.startswith("LEAP failed"):
            found.append((tick, "springt doch nicht", RED))
        elif kind == "SETBACK":
            found.append((tick, "Server setzt ihn zurück", RED))
    still = 0
    for i, row in enumerate(rows[:trip.length] + [None]):
        if row and row["ground"] and trip.step[i] < 0.03:
            still += 1
            continue
        if still >= 6:
            found.append((i - still, f"steht still, {number(still / TICKS)} s", RED))
        still = 0
    lit = -BURNS
    for i, (a, b) in enumerate(zip(rows, rows[1:])):
        place = burning(terrain, b["at"])
        if place:
            lit = i + 1
        if b["hp"] < a["hp"]:
            text = "Schaden, steht im Feuer" if place == "Feuer" else "Schaden, steht in Lava" if place else "Schaden, brennt noch" if i + 1 - lit < BURNS else "Schaden"
            found.append((i + 1, text, RED))
        if "J" in b["keys"] and "J" not in a["keys"] and a["ground"]:
            found.append((i + 1, "Sprung", BLUE))
    if trip.outcome == "arrived":
        found.append((trip.length, "angekommen", GREEN))
    elif trip.outcome == "gave_up":
        found.append((trip.length, "gibt auf", RED))
    # The landing says more than the plan it causes; damage in a row is one mark.
    found.sort(key=lambda mark: mark[0])
    kept = []
    for mark in found:
        if any(mark[1] == old[1] and mark[1].startswith("Schaden") and mark[0] - old[0] < 12 for old in kept):
            continue
        lasts = max(MARK_TICKS, int(re.sub(r"\D", "", mark[1]) or 0) * TICKS // 10) if mark[1].startswith("steht still") else MARK_TICKS
        kept.append((*mark, lasts))
    return kept


class WayMap:
    """The whole way from the top, turned in quarter turns so that it runs along the long side."""

    def __init__(self, terrain, trip, width=MAP[2]):
        self.width = width
        points = [row["at"] for row in trip.rows]
        ground = Image.fromarray(terrain.map(points))
        xs, zs = [p[0] - terrain.x0 for p in points], [p[2] - terrain.z0 for p in points]
        height = MAP[3]
        pad = 6
        low, high = (min(xs) - pad, min(zs) - pad), (max(xs) + pad, max(zs) + pad)
        self.turned = high[1] - low[1] > high[0] - low[0]
        across, down = (high[1] - low[1], high[0] - low[0]) if self.turned else (high[0] - low[0], high[1] - low[1])
        self.middle = (width / 2, (height + TOP) / 2)  # free of the legend
        self.scale = min(24.0, (width - 40) / across, (height - TOP) / down)
        center = ((low[0] + high[0]) / 2, (low[1] + high[1]) / 2)
        # Start left: north to the left or to the right, west to the left or to the right.
        self.sign = 1.0
        ends = (points[0], points[-1])
        if (ends[1][2] < ends[0][2]) if self.turned else (ends[1][0] < ends[0][0]):
            self.sign = -1.0
        self.center, self.origin = center, (terrain.x0, terrain.z0)
        inverse = 1.0 / (self.scale * self.sign)
        if self.turned:  # u runs along z, v against x (a quarter turn, no mirror)
            matrix = (0, -inverse, center[0] + self.middle[1] * inverse, inverse, 0, center[1] - self.middle[0] * inverse)
        else:
            matrix = (inverse, 0, center[0] - self.middle[0] * inverse, 0, inverse, center[1] - self.middle[1] * inverse)
        self.ground = ground.transform((width, height), Image.Transform.AFFINE, matrix, Image.Resampling.NEAREST, fillcolor=(14, 14, 20))
        self.points = [self.spot(p) for p in points]
        self.trip = trip
        self.jumps = [step > JUMP for step in trip.step]
        self.done = 0
        self.walked = self.ground.copy()
        draw = ImageDraw.Draw(self.walked)
        for i in range(1, len(points)):
            if not self.jumps[i]:
                draw.line((*self.points[i - 1], *self.points[i]), fill=(236, 236, 240), width=2)
            else:
                self.dashes(draw, self.points[i - 1], self.points[i], (190, 170, 205))
        self.flag(draw, self.points[0], "Start", GREEN, self.points[-1])
        self.flag(draw, self.spot(trip.goal), "Ziel", ORANGE, self.points[0])

    def spot(self, point):
        x, z = point[0] - self.origin[0] - self.center[0], point[2] - self.origin[1] - self.center[1]
        u, v = (z, -x) if self.turned else (x, z)
        return self.middle[0] + u * self.scale * self.sign, self.middle[1] + v * self.scale * self.sign

    @staticmethod
    def dashes(draw, a, b, color):
        length = math.dist(a, b)
        for n in range(0, int(length / 14) + 1):
            p, q = (min(1.0, (n * 14 + d) / max(1.0, length)) for d in (0, 6))
            draw.line((a[0] + (b[0] - a[0]) * p, a[1] + (b[1] - a[1]) * p, a[0] + (b[0] - a[0]) * q, a[1] + (b[1] - a[1]) * q), fill=color, width=2)

    def flag(self, draw, at, text, color, other):
        draw.ellipse((at[0] - 8, at[1] - 8, at[0] + 8, at[1] + 8), fill=color, outline=BACK, width=2)
        width = draw.textlength(text, font=F["mid"])
        x = max(8, min(self.width - width - 8, at[0] - width / 2))
        above = at[1] <= other[1] and at[1] > TOP + 50 or at[1] > MAP[3] - 60
        draw.text((x, at[1] + (-46 if above else 14)), text, font=F["mid"], fill=color, stroke_width=4, stroke_fill=BACK)

    def picture(self, moment, tick):
        draw = ImageDraw.Draw(self.walked)
        while self.done < moment["i"]:
            self.done += 1
            draw.line((*self.points[self.done - 1], *self.points[self.done]), fill=VIOLET if self.jumps[self.done] else YELLOW, width=5)
        page = self.walked.copy()
        draw = ImageDraw.Draw(page)
        at = self.spot(moment["at"])
        if not self.jumps[min(len(self.points) - 1, self.done + 1)]:
            draw.line((*self.points[self.done], *at), fill=YELLOW, width=5)
        if isinstance(self, SideMap):
            draw.ellipse((at[0] - 9, at[1] - 9, at[0] + 9, at[1] + 9), fill=WHITE, outline=BACK, width=2)
            return page
        yaw = math.radians(moment["yaw"])
        ahead = self.spot((moment["at"][0] - math.sin(yaw), 0, moment["at"][2] + math.cos(yaw)))
        angle = math.atan2(ahead[1] - at[1], ahead[0] - at[0])
        shape = [(at[0] + r * math.cos(angle + a), at[1] + r * math.sin(angle + a)) for r, a in ((20, 0.0), (15, 2.5), (6, math.pi), (15, -2.5))]
        draw.polygon(shape, fill=WHITE, outline=BACK, width=2)
        return page


class SideMap(WayMap):
    """The building from the south, cut open where the box of the video begins, with the way inside: east is to the right."""

    def __init__(self, terrain, trip, cut):
        self.width, height = SIDE, MAP[3]
        a, points = cut["inside"], [row["at"] for row in trip.rows]
        low, high = min(p[1] for p in points) - 4, max(p[1] for p in [*points, trip.goal]) + 6
        self.scale = (height - TOP) / (high - low)
        self.x0, self.top, middle = 0.0, high, (a[0] + a[3]) / 2
        self.x0 = middle - self.width / 2 / self.scale
        xs = numpy.arange(math.floor(self.x0), math.ceil(self.x0 + self.width / self.scale) + 1)
        ys = numpy.arange(math.floor(low), math.ceil(high) + 1)[::-1]
        front = cut["box"][2] - terrain.z0
        depth = 26
        slab = terrain.blocks[ys[:, None, None], numpy.arange(front - 1, front - 1 - depth, -1)[None, :, None], (xs - terrain.x0)[None, None, :]]
        solid = ~terrain.thin[slab] | numpy.array(["ladder" in name for name in terrain.names])[slab]
        first = solid.argmax(1)
        ids = numpy.take_along_axis(slab, first[:, None, :], 1)[:, 0]
        palette = terrain.palette.copy()
        palette[[n for n, name in enumerate(terrain.names) if "ladder" in name]] = (255, 214, 120)
        color = palette[ids] * numpy.clip(0.95 - first * 0.045, 0.2, 1.0)[..., None]
        color[~solid.any(1)] = (14, 14, 20)
        ground = Image.fromarray(color.clip(0, 255).astype(numpy.uint8))
        inverse = 1.0 / self.scale
        self.ground = ground.transform((self.width, height), Image.Transform.AFFINE, (inverse, 0, self.x0 - xs[0], 0, inverse, (ys[0] + 1 - high) - TOP * inverse), Image.Resampling.NEAREST, fillcolor=(14, 14, 20))
        self.points = [self.spot(p) for p in points]
        self.trip, self.done = trip, 0
        self.jumps = [step > JUMP for step in trip.step]
        self.walked = self.ground.copy()
        draw = ImageDraw.Draw(self.walked)
        for i in range(1, len(points)):
            if self.jumps[i]:
                self.dashes(draw, self.points[i - 1], self.points[i], (190, 170, 205))
            else:
                draw.line((*self.points[i - 1], *self.points[i]), fill=(236, 236, 240), width=2)
        self.flag(draw, self.points[0], "Start", GREEN, self.points[-1])
        self.flag(draw, self.spot(trip.goal), "Ziel", ORANGE, self.points[0])

    def spot(self, point):
        return (point[0] - self.x0) * self.scale, TOP + (self.top - point[1]) * self.scale


def pill(draw, x, y, text, color, right=False, size="pill"):
    width = draw.textlength(text, font=F[size])
    if right:
        x -= width + 28
    draw.rounded_rectangle((x, y, x + width + 28, y + F[size].size + 18), 10, fill=(12, 12, 18, 205))
    draw.text((x + 14, y + 6), text, font=F[size], fill=color)


KEYS = [("W", "W", 1, 0, 1.0), ("A", "A", 0, 1, 1.0), ("S", "S", 1, 1, 1.0), ("D", "D", 2, 1, 1.0)]


def keys(draw, x, y, pressed):
    side, gap = 62, 7

    def key(left, top, width, text, on):
        draw.rounded_rectangle((left, top, left + width, top + side), 9, fill=YELLOW if on else CARD, outline=YELLOW if on else EDGE, width=2)
        draw.text((left + width / 2, top + side / 2), text, font=F["key"], fill=BACK if on else GRAY, anchor="mm")

    for text, name, column, row, _ in KEYS:
        key(x + column * (side + gap), y + row * (side + gap), side, text, name in pressed)
    wide = x + 3 * (side + gap) + 26
    key(wide, y, 178, "Sprung", "J" in pressed)
    key(wide, y + side + gap, 178, "Schleichen", "C" in pressed)


def panel(draw, clip, trip, tick, moment, happened, count):
    x = PANEL + 34
    draw.rectangle((PANEL, 544, W, H), fill=BACK)
    draw.text((x, 560), f"Weg {clip['way']} von {count}", font=F["mid"], fill=GRAY)
    draw.text((x, 594), clip["title"], font=F["title"], fill=WHITE)
    done = tick >= trip.length
    now, best = min(tick, trip.length) / TICKS, trip.best / TICKS if trip.best and trip.best > 0 else None
    for left, name, value, color in ((0, "Zeit", number(now) + " s", GREEN if done else WHITE), (212, "beste Zeit" if best else "Höhe", number(best) + " s" if best else f"{moment['at'][1]:.0f}", GRAY),
                                     (440, "Blöcke pro s", number(moment["speed"]), WHITE)):
        draw.text((x + left, 664), name, font=F["small"], fill=GRAY)
        draw.text((x + left, 688), value, font=F["big"], fill=color)
    keys(draw, x, 772, moment["keys"] if not done else "")
    y = 932
    if done and not best:
        draw.text((x, y), f"{'angekommen' if trip.outcome == 'arrived' else 'gibt auf'} nach {number(now)} s", font=F["mid"], fill=GREEN if trip.outcome == "arrived" else RED)
        y += 40
    elif done:
        factor = trip.length / trip.best
        text = f"{number(now)} s statt {number(best)} s: {number(factor)}-mal so lang" if factor >= 1.1 else "fast so schnell wie möglich"
        draw.text((x, y), text, font=F["mid"], fill=RED if factor >= 1.5 else ORANGE if factor >= 1.25 else GREEN)
        y += 40
    for age, (at, text, color, _) in enumerate(happened[::-1][:4 - (1 if done else 0)]):
        draw.text((x, y), f"{number(at / TICKS)} s", font=F["text"], fill=DIM)
        draw.text((x + 96, y), text, font=F["text"], fill=color if age == 0 else tuple(int(c * (0.75 - 0.12 * age)) for c in color))
        y += 35


def compose(clip, trip, way, side, spans, views, tick, count, all_marks, intro):
    page = Image.new("RGB", (W, H), BACK)
    for n, view in enumerate(views):
        page.paste(view, (n * VIEW[0] + (2 if n else 0), 0))
    moment = trip.moment(tick)
    page.paste(way.picture(moment, tick), MAP[:2])
    if side:
        page.paste(side.picture(moment, tick), (MAP[2] - SIDE, MAP[1]))
    draw = ImageDraw.Draw(page, "RGBA")
    draw.rectangle((VIEW[0] - 2, 0, VIEW[0] + 1, VIEW[1]), fill=BACK)
    pill(draw, 16, 14, "Sicht des Spielers", GRAY, size="small")
    pill(draw, VIEW[0] + 18, 14, "Turm aufgeschnitten, von Süden" if span_of(spans, tick) else "von hinten oben", GRAY, size="small")
    pill(draw, 12, MAP[1] + 10, "Karte von oben", GRAY, size="small")
    legend = 224
    for text, color in (("gelaufen", YELLOW), ("Warp", VIOLET), ("noch vor ihm", WHITE))[:2 if side else 3]:
        width = draw.textlength(text, font=F["small"]) + 58
        draw.rounded_rectangle((legend, MAP[1] + 10, legend + width, MAP[1] + 49), 8, fill=(12, 12, 18, 205))
        draw.line((legend + 12, MAP[1] + 30, legend + 36, MAP[1] + 30), fill=color, width=5)
        draw.text((legend + 46, MAP[1] + 16), text, font=F["small"], fill=GRAY)
        legend += width + 8
    if side:
        draw.rectangle((MAP[2] - SIDE - 2, MAP[1], MAP[2] - SIDE + 1, H), fill=BACK)
        pill(draw, MAP[2] - SIDE + 12, MAP[1] + 10, "Turm von der Seite", GRAY, size="small")
    happened = [mark for mark in all_marks if mark[0] <= tick]
    panel(draw, clip, trip, tick, moment, happened, count)
    # The newest marks also in the picture, where one looks.
    y = 62
    for _, text, color, _ in [mark for mark in happened if tick - mark[0] < mark[3]][-2:]:
        pill(draw, 16, y, text, color)
        y += 52
    if intro:
        text = f"Weg {clip['way']} von {count}: {clip['title']}"
        width = draw.textlength(text, font=F["intro"])
        draw.rounded_rectangle((W / 2 - width / 2 - 40, 216, W / 2 + width / 2 + 40, 324), 16, fill=(12, 12, 18, 225))
        draw.text((W / 2, 270), text, font=F["intro"], fill=WHITE, anchor="mm")
    return page


def main():
    video, shots, out = json.load(open(sys.argv[1], encoding="utf-8")), sys.argv[2], sys.argv[3]
    only = {int(value) for value in sys.argv[4].split(",")} if len(sys.argv) > 4 else None  # single pictures of the video as PNG
    fps, clips = video["fps"], video["clips"]
    count = video.get("ways") or max(clip["way"] for clip in clips)  # "ways" and "seconds" of the whole video, if this is a part of it
    trips = [Trip(clip["log"], clip["trip"], clip.get("profile", "p1")) for clip in clips]
    seconds = video.get("seconds") or sum(BEFORE + AFTER + len(pictures(trip, fps)) / fps for trip in trips)
    rate = int(min(9000, MEGABYTES * 8000 / seconds))
    raw = out + ".tmp.mkv"
    encoder = None
    if only is None:
        encoder = subprocess.Popen(["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(fps), "-i", "-", "-c:v", "libx264",
                                    "-preset", "veryfast", "-crf", "12", raw], stdin=subprocess.PIPE)
    frame, first, index = 0, 0, []
    for number_, (clip, trip) in enumerate(zip(clips, trips)):
        ticks = pictures(trip, fps)
        terrain = Terrain(video["terrain"], [row["at"] for row in trip.rows])
        cut = video.get("cut")
        trip.best = None if cut else trip.best  # the height says more there
        way = WayMap(terrain, trip, MAP[2] - SIDE if cut else MAP[2])
        side, spans = SideMap(terrain, trip, cut) if cut else None, inside(cut, trip)
        found = marks(trip, terrain)
        index.append((frame / fps, clip, trip, found))
        order = [0] * int(BEFORE * fps) + list(range(len(ticks))) + [len(ticks) - 1] * int(AFTER * fps)
        for place, n in enumerate(order):
            if only is None or frame in only:
                views = [Image.open(f"{shots}.frames/{first + view * len(ticks) + n:05d}.png").convert("RGB") for view in (0, 1)]
                views = [view if view.size == VIEW else view.resize(VIEW, Image.Resampling.LANCZOS) for view in views]
                page = compose(clip, trip, way, side, spans, views, ticks[n], count, found, place < BEFORE * fps)
                edge = min(1.0, (place + 1) / (FADE * fps), (len(order) - place) / (FADE * fps))
                if edge < 1.0:
                    page = Image.blend(Image.new("RGB", page.size, BACK), page, edge)
                if encoder:
                    encoder.stdin.write(page.tobytes())
                else:
                    page.save(f"{out}.{frame:05d}.png")
            frame += 1
        first += 2 * len(ticks)
    for start, clip, trip, found in index:
        print(f"{int(start // 60)}:{start % 60:04.1f}  Weg {clip['way']} {clip['title']} ({clip['trip']}): {trip.length / TICKS:.1f} s, best {(trip.best or -20) / TICKS:.1f} s, starts moving at {start + BEFORE:.1f} s")
        for tick, text, _, _ in found:
            print(f"        tick {tick:3d}  {text}")
    if encoder:
        encoder.stdin.close()
        if encoder.wait():
            raise SystemExit("ffmpeg failed")
        for run in (1, 2):
            target = ["-f", "null", os.devnull] if run == 1 else ["-movflags", "+faststart", out]
            subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", raw, "-c:v", "libx264", "-preset", "slow", "-pix_fmt", "yuv420p", "-b:v", f"{rate}k", "-pass", str(run),
                            "-passlogfile", out + ".pass", "-an", *target], check=True)
        for name in (raw, out + ".pass-0.log", out + ".pass-0.log.mbtree"):
            os.path.exists(name) and os.remove(name)
        print(f"{frame / fps:.1f} s, {os.path.getsize(out) / 1e6:.1f} MB, {rate} kbit/s")


if __name__ == "__main__":
    main()
