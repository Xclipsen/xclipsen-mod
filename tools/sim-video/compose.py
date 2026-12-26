"""Lays out the pictures of the video: the trip from outside, through his eyes, on the map, its height, the keys and what happened.
German labels: the video is for la."""
import math
import os
import re
import subprocess

import numpy
from PIL import Image, ImageDraw, ImageFont

from shots import BIG, FPS, SMALL_EVERY, name
from terrain import BARRIER
from trips import JUMP, TICKS

W, H = 1600, 900
GAP = 4
RIGHT = BIG[0] + GAP
SMALL = (W - RIGHT, 268)
MAP = (RIGHT, SMALL[1] + GAP, W - RIGHT, BIG[1] - SMALL[1] - GAP)
PANEL = (0, BIG[1] + GAP, BIG[0], H - BIG[1] - GAP)
HEIGHTS = (RIGHT, PANEL[1], W - RIGHT, PANEL[3])
MEGABYTES = 21.0  # the pieces go over it a little
STANDS = FPS  # pictures the video stands still at its start and at its end
MARK_TICKS = 16
BURNS = 160  # ticks after the last touch of fire
BACK, CARD, EDGE = (13, 13, 18), (23, 24, 32), (52, 54, 68)
WHITE, GRAY, DIM = (244, 245, 250), (168, 172, 188), (104, 108, 124)
YELLOW, VIOLET, RED, GREEN, BLUE, ORANGE = (255, 230, 0), (200, 100, 255), (255, 92, 92), (112, 226, 150), (110, 180, 255), (255, 166, 64)
FONTS = "/usr/share/fonts/truetype/dejavu/DejaVuSans"


def font(size, bold=False):
    return ImageFont.truetype(FONTS + ("-Bold" if bold else "") + ".ttf", size)


F = {key: font(size, bold) for key, size, bold in (("title", 30, True), ("big", 40, True), ("mid", 22, True), ("text", 20, False), ("small", 17, False), ("key", 21, True), ("pill", 24, True), ("intro", 44, True))}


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
        elif kind == "FELL" and "planned=0" in text:
            found.append((tick, f"stürzt {number(float(text.split()[1]))} Blöcke", RED))
        elif kind == "SETBACK":
            found.append((tick, "Server setzt ihn zurück", RED))
    found += [(tick, f"steht still, {number(ticks / TICKS)} s", RED) for tick, ticks in trip.stops()]
    lit, unseen = -BURNS, -BURNS
    for i, (a, b) in enumerate(zip(rows, rows[1:])):
        place = burning(terrain, b["at"])
        if place:
            lit = i + 1
        if b["ground"] and terrain.at(b["at"][0], b["at"][1] - 0.05, b["at"][2]) == BARRIER:
            if i - unseen > 2 * TICKS:
                found.append((i + 1, "unsichtbarer Boden", GRAY))
            unseen = i
        if b["hp"] < a["hp"]:
            text = "Schaden, steht im Feuer" if place == "Feuer" else "Schaden, steht in Lava" if place else "Schaden, brennt noch" if i + 1 - lit < BURNS else "Schaden"
            found.append((i + 1, text, RED))
        if "J" in b["keys"] and "J" not in a["keys"] and a["ground"]:
            found.append((i + 1, "Sprung", BLUE))
    if trip.outcome in ENDS:
        found.append((trip.length, *ENDS[trip.outcome]))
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

    def __init__(self, terrain, trip):
        width, height = MAP[2:]
        points = [row["at"] for row in trip.rows]
        ground = Image.fromarray(terrain.map(points))
        xs, zs = [p[0] - terrain.x0 for p in (*points, trip.goal)], [p[2] - terrain.z0 for p in (*points, trip.goal)]
        low, high = (min(xs) - 6, min(zs) - 6), (max(xs) + 6, max(zs) + 6)
        self.turned = high[1] - low[1] > high[0] - low[0]
        across, down = (high[1] - low[1], high[0] - low[0]) if self.turned else (high[0] - low[0], high[1] - low[1])
        self.middle = (width / 2, height / 2)
        self.scale = min(14.0, (width - 30) / across, (height - 70) / down)
        center = ((low[0] + high[0]) / 2, (low[1] + high[1]) / 2)
        # Start left: north to the left or to the right, west to the left or to the right.
        ends = (points[0], points[-1])
        self.sign = -1.0 if ((ends[1][2] < ends[0][2]) if self.turned else (ends[1][0] < ends[0][0])) else 1.0
        self.center, self.origin = center, (terrain.x0, terrain.z0)
        inverse = 1.0 / (self.scale * self.sign)
        if self.turned:  # u runs along z, v against x (a quarter turn, no mirror)
            matrix = (0, -inverse, center[0] + self.middle[1] * inverse, inverse, 0, center[1] - self.middle[0] * inverse)
        else:
            matrix = (inverse, 0, center[0] - self.middle[0] * inverse, 0, inverse, center[1] - self.middle[1] * inverse)
        ground = ground.transform((width, height), Image.Transform.AFFINE, matrix, Image.Resampling.NEAREST, fillcolor=(14, 14, 20))
        self.walk = Walk(ground, [self.spot(p) for p in points], trip)
        draw = ImageDraw.Draw(self.walk.empty)
        flag(draw, self.walk.points[0], "Start", GREEN, self.walk.points[-1])
        flag(draw, self.spot(trip.goal), "Ziel", ORANGE, self.walk.points[0])
        pill(draw, 8, 8, "Karte", GRAY, size="small")

    def spot(self, point):
        x, z = point[0] - self.origin[0] - self.center[0], point[2] - self.origin[1] - self.center[1]
        u, v = (z, -x) if self.turned else (x, z)
        return self.middle[0] + u * self.scale * self.sign, self.middle[1] + v * self.scale * self.sign

    def picture(self, moment):
        at = self.spot(moment["at"])
        page = self.walk.picture(moment["i"], at)
        yaw = math.radians(moment["yaw"])
        ahead = self.spot((moment["at"][0] - math.sin(yaw), 0, moment["at"][2] + math.cos(yaw)))
        angle = math.atan2(ahead[1] - at[1], ahead[0] - at[0])
        shape = [(at[0] + r * math.cos(angle + a), at[1] + r * math.sin(angle + a)) for r, a in ((16, 0.0), (12, 2.5), (5, math.pi), (12, -2.5))]
        ImageDraw.Draw(page).polygon(shape, fill=WHITE, outline=BACK, width=2)
        return page


class HeightLine:
    """How high he is, over the time."""

    def __init__(self, trip):
        width, height = HEIGHTS[2:]
        ys = [row["at"][1] for row in trip.rows]
        self.low, high = min(*ys, trip.goal[1]) - 1, max(*ys, trip.goal[1]) + 1
        self.wide, self.high = (width - 28) / max(1, len(ys) - 1), (height - 76) / max(12.0, high - self.low)
        page = Image.new("RGB", (width, height), CARD)
        draw = ImageDraw.Draw(page)
        goal = self.y(trip.goal[1])
        for left in range(14, width - 14, 14):
            draw.line((left, goal, left + 6, goal), fill=ORANGE, width=1)
        self.walk = Walk(page, [(self.x(tick), self.y(y)) for tick, y in enumerate(ys)], trip)
        draw = ImageDraw.Draw(self.walk.empty)
        pill(draw, 8, 8, f"Höhe, Ziel auf {trip.goal[1]:.0f}", GRAY, size="small")

    def x(self, tick):
        return 14 + tick * self.wide

    def y(self, height):
        return HEIGHTS[3] - 22 - (height - self.low) * self.high

    def picture(self, moment, tick):
        at = self.x(tick), self.y(moment["at"][1])
        page = self.walk.picture(moment["i"], at)
        ImageDraw.Draw(page).ellipse((at[0] - 6, at[1] - 6, at[0] + 6, at[1] + 6), fill=WHITE, outline=BACK, width=2)
        return page


class Walk:
    """A line that is still ahead of him (white) and turns yellow behind him, violet where he warped."""

    def __init__(self, ground, points, trip):
        self.points, self.jumps = points, [step > JUMP for step in trip.step]
        self.empty = ground
        draw = ImageDraw.Draw(self.empty)
        for i in range(1, len(points)):
            if self.jumps[i]:
                self.dashes(draw, points[i - 1], points[i], (190, 170, 205))
            else:
                draw.line((*points[i - 1], *points[i]), fill=(236, 236, 240), width=2)
        self.walked, self.done = None, 0

    @staticmethod
    def dashes(draw, a, b, color):
        length = math.dist(a, b)
        for n in range(0, int(length / 14) + 1):
            p, q = (min(1.0, (n * 14 + d) / max(1.0, length)) for d in (0, 6))
            draw.line((a[0] + (b[0] - a[0]) * p, a[1] + (b[1] - a[1]) * p, a[0] + (b[0] - a[0]) * q, a[1] + (b[1] - a[1]) * q), fill=color, width=2)

    def picture(self, i, at):
        if self.walked is None or i < self.done:
            self.walked, self.done = self.empty.copy(), 0
        draw = ImageDraw.Draw(self.walked)
        while self.done < i:
            self.done += 1
            draw.line((*self.points[self.done - 1], *self.points[self.done]), fill=VIOLET if self.jumps[self.done] else YELLOW, width=4)
        page = self.walked.copy()
        if not self.jumps[min(len(self.points) - 1, self.done + 1)]:
            ImageDraw.Draw(page).line((*self.points[self.done], *at), fill=YELLOW, width=4)
        return page


def flag(draw, at, text, color, other):
    draw.ellipse((at[0] - 6, at[1] - 6, at[0] + 6, at[1] + 6), fill=color, outline=BACK, width=2)
    width = draw.textlength(text, font=F["mid"])
    x = max(8, min(MAP[2] - width - 8, at[0] - width / 2))
    above = at[1] <= other[1] and at[1] > 76 or at[1] > MAP[3] - 46
    draw.text((x, at[1] + (-36 if above else 10)), text, font=F["mid"], fill=color, stroke_width=4, stroke_fill=BACK)


def pill(draw, x, y, text, color, right=False, size="pill"):
    width = draw.textlength(text, font=F[size])
    if right:
        x -= width + 20
    draw.rounded_rectangle((x, y, x + width + 20, y + F[size].size + 13), 8, fill=(12, 12, 18, 205))
    draw.text((x + 10, y + 5), text, font=F[size], fill=color)


def keys(draw, x, y, pressed):
    side, gap = 50, 6

    def key(left, top, width, text, on):
        draw.rounded_rectangle((left, top, left + width, top + side), 8, fill=YELLOW if on else CARD, outline=YELLOW if on else EDGE, width=2)
        draw.text((left + width / 2, top + side / 2), text, font=F["key"], fill=BACK if on else GRAY, anchor="mm")

    for text, column, row in (("W", 1, 0), ("A", 0, 1), ("S", 1, 1), ("D", 2, 1)):
        key(x + column * (side + gap), y + row * (side + gap), side, text, text in pressed)
    key(x + 3 * (side + gap) + 14, y, 146, "Sprung", "J" in pressed)
    key(x + 3 * (side + gap) + 14, y + side + gap, 146, "Schleichen", "C" in pressed)


ENDS = {"arrived": ("angekommen", GREEN), "gave_up": ("gibt auf", RED), "no_way": ("findet keinen Weg", RED), "stuck": ("hängt fest", RED), "fall": ("abgestürzt", RED), "lava": ("in der Lava", RED),
        "timeout": ("braucht zu lange", RED), "fell_into_the_void": ("fällt ins Nichts", RED)}


class Page:
    """Every picture of the video of one trip. `title` and `source` stand in it: what way it is, and what drove him there."""

    def __init__(self, trip, terrain, camera, title, source, pace):
        self.trip, self.title, self.source, self.pace = trip, title, source, pace
        self.cuts = [(cut.first, cut.last + 1, "aufgeschnitten, ohne Decke" if cut.yaw is None else "aufgeschnitten, von außen") for cut in camera.cuts]
        self.map, self.heights = WayMap(terrain, trip), HeightLine(trip)
        self.marks = marks(trip, terrain)

    def picture(self, tick, big, small, intro=False):
        trip, moment = self.trip, self.trip.moment(tick)
        page = Image.new("RGB", (W, H), BACK)
        page.paste(big, (0, 0))
        page.paste(small, (RIGHT, 0))
        page.paste(self.map.picture(moment), MAP[:2])
        page.paste(self.heights.picture(moment, tick), HEIGHTS[:2])
        draw = ImageDraw.Draw(page, "RGBA")
        pill(draw, 12, 10, next((text for first, last, text in self.cuts if first <= tick < last), "von hinten oben"), GRAY, size="small")
        pill(draw, RIGHT + 8, 8, "seine Sicht", GRAY, size="small")
        happened = [mark for mark in self.marks if mark[0] <= tick]
        # The newest marks also in the picture, where one looks.
        y = 48
        for _, text, color, _ in [mark for mark in happened if tick - mark[0] < mark[3] * self.pace][-2:]:
            pill(draw, 12, y, text, color)
            y += 44
        self.panel(draw, tick, moment, happened)
        if intro:
            size = next((size for size in range(F["intro"].size, 16, -2) if draw.textlength(self.title, font=font(size, True)) < BIG[0] - 100), 16)
            width = draw.textlength(self.title, font=font(size, True))
            draw.rounded_rectangle((BIG[0] / 2 - width / 2 - 30, 440, BIG[0] / 2 + width / 2 + 30, 530), 14, fill=(12, 12, 18, 225))
            draw.text((BIG[0] / 2, 485), self.title, font=font(size, True), fill=WHITE, anchor="mm")
        return page

    def panel(self, draw, tick, moment, happened):
        trip, top = self.trip, PANEL[1]
        draw.text((24, top + 14), self.title, font=F["title"], fill=WHITE)
        draw.text((24, top + 54), self.source, font=F["small"], fill=GRAY)
        done = tick >= trip.length
        for left, label, value, color in ((24, "Zeit", number(min(tick, trip.length) / TICKS) + " s", ENDS.get(trip.outcome, ("", ORANGE))[1] if done else WHITE), (202, "Höhe", f"{moment['at'][1]:.0f}", WHITE),
                                          (316, "Blöcke pro s", number(moment["speed"]), WHITE)):
            draw.text((left, top + 106), label, font=F["small"], fill=GRAY)
            draw.text((left, top + 128), value, font=F["big"], fill=color)
        if done:
            text, color = ENDS.get(trip.outcome, ("zu Ende: " + trip.outcome.replace("_", " "), ORANGE))
            draw.text((24, top + 200), f"{text} nach {number(trip.length / TICKS)} s", font=F["mid"], fill=color)
        keys(draw, 460, top + 112, "" if done else moment["keys"])
        for age, (at, text, color, _) in enumerate(happened[::-1][:6]):
            y = top + 96 + age * 27
            draw.text((812, y), f"{number(at / TICKS)} s", font=F["text"], fill=DIM)
            draw.text((882, y), text, font=F["text"], fill=color if age == 0 else tuple(int(c * (0.75 - 0.09 * age)) for c in color))

    def part(self, folder, out, pictures, first, last, megabytes):
        """A piece of the video from the pictures (number, tick) in `folder`."""
        rate = int(min(9000, megabytes * 8000))
        encoder = subprocess.Popen(["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-preset", "veryfast", "-crf", "23",
                                    "-maxrate", f"{rate}k", "-bufsize", f"{2 * rate}k", "-pix_fmt", "yuv420p", "-threads", "2", out], stdin=subprocess.PIPE)
        small = None
        for place, (n, tick) in enumerate(pictures):
            big = Image.open(os.path.join(folder, name(n)))
            if small is None or n % SMALL_EVERY == 0:
                small = Image.open(os.path.join(folder, name(n - n % SMALL_EVERY, True))).resize(SMALL)
            if first and place == 0:
                encoder.stdin.write(self.picture(tick, big, small, intro=True).tobytes() * STANDS)
            shown = self.picture(tick, big, small).tobytes()
            encoder.stdin.write(shown * (1 + STANDS * (last and place == len(pictures) - 1)))
        encoder.stdin.close()
        if encoder.wait():
            raise SystemExit("ffmpeg failed")
        return out


def join(parts, out):
    with open(out + ".txt", "w", encoding="utf-8") as handle:
        handle.write("".join(f"file '{os.path.abspath(part)}'\n" for part in parts))
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "concat", "-safe", "0", "-i", out + ".txt", "-c", "copy", "-movflags", "+faststart", out], check=True)
    os.remove(out + ".txt")


def sheet(folder, pictures, out, columns=4):
    """The first look: a few moments of the trip on one picture."""
    width, height = 480, 270
    result = Image.new("RGB", (columns * width, math.ceil(len(pictures) / columns) * height), BACK)
    for place, (n, tick) in enumerate(pictures):
        view = Image.open(os.path.join(folder, name(n))).resize((width, height))
        pill(ImageDraw.Draw(view, "RGBA"), 6, 6, f"{number(tick / TICKS)} s", WHITE, size="small")
        result.paste(view, (place % columns * width, place // columns * height))
    result.save(out)
