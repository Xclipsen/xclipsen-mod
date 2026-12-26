"""Reads one recorded trip from a log of the travel simulation or of the offline walker and says what the player did at any moment of it."""
import math
import re

STAMP = r"\[Trips t=(\d+)\] "
TICK = re.compile(STAMP + r"TICK (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) slot=(\d+) ground=(\d)(.*)")
LINE = re.compile(STAMP + r"(EVENT|TRIP|SETBACK|WARPED|FELL|PLACE|SIM) (.*)")
START = re.compile(r"\[Trips\] START .*?profile=(\S+)")
JUMP = 2.0  # blocks in one tick: a warp
STILL = 6  # ticks
EYES, EYES_SNEAKING = 1.62, 1.27
TICKS = 20


def fields(text):
    return dict(part.split("=", 1) for part in text.split() if "=" in part)


def wrap(degrees):
    return (degrees + 180.0) % 360.0 - 180.0


class Trip:
    """`name` is the id in the log ("4b#1" or "crimson/4b#1"); of several profiles the wanted one."""

    def __init__(self, path, name, profile="p1"):
        self.name, self.rows, self.length = name, [], None
        self.events = []  # (tick, kind, text)
        self.offline = False
        lines, current = [], profile
        with open(path, encoding="utf-8", errors="replace") as handle:
            for line in handle:
                if match := START.search(line):
                    current = match[1].lower()
                    self.offline |= "trips=offline" in line
                elif current != profile.lower():
                    continue
                elif match := TICK.search(line):
                    if self.same(match[2]):
                        extra = fields(match[12])
                        self.rows.append(dict(
                            t=int(match[1]), at=(float(match[3]), float(match[4]), float(match[5])), yaw=float(match[6]), pitch=float(match[7]),
                            keys=match[8].replace("-", ""), phase=match[9], slot=int(match[10]), ground=match[11] == "1", hp=float(extra.get("hp", 20))))
                elif match := LINE.search(line):
                    lines.append((int(match[1]), match[2], match[3]))
        if not self.rows:
            raise SystemExit(f"{path}: there is no trip {name} of profile {profile}")
        first, last = self.rows[0]["t"], self.rows[-1]["t"]
        self.goal, self.outcome = None, "cut_off"
        for tick, kind, text in lines:
            if first - 1 <= tick <= last:
                self.events.append((max(0, tick - first), kind, text))
                if kind == "TRIP" and (match := re.search(r" end (\S+) ticks=(\d+)", text)):
                    self.outcome, self.length = match[1], int(match[2])
                if kind == "TRIP" and (match := re.search(r" begin \S+ -> ([-\d.]+),([-\d.]+),([-\d.]+)", text)):
                    self.goal = (float(match[1]) + 0.5, float(match[2]), float(match[3]) + 0.5)
        self.length = self.length or len(self.rows)
        self.asked = self.goal or self.rows[-1]["at"]
        self.goal = self.asked if self.outcome != "arrived" else self.rows[-1]["at"]  # where he wanted to go, if he never got there
        self.short = min(math.dist(row["at"], self.goal) for row in self.rows)  # blocks between the goal and the nearest he came
        self.prepare()

    def stops(self):
        """Every time he stands still on the ground, as (tick, ticks); the wait at the start is the first."""
        found, still = [], 0
        for i, row in enumerate(self.rows[:self.length] + [None]):
            if row and row["ground"] and self.step[i] < 0.03:
                still += 1
                continue
            if still >= STILL:
                found.append((i - still, still))
            still = 0
        return found

    def falls(self):
        return sum(kind == "FELL" and "planned=0" in text for _, kind, text in self.events)

    def same(self, name):
        return name == self.name or name.rsplit("/", 1)[-1] == self.name

    def prepare(self):
        """What the log does not say outright: steps, smoothed eye height, body, legs and the direction of the way."""
        rows = self.rows
        self.yaw = [rows[0]["yaw"]]
        for row in rows[1:]:
            self.yaw.append(self.yaw[-1] + wrap(row["yaw"] - self.yaw[-1]))
        self.step = [0.0] + [math.dist(a["at"], b["at"]) for a, b in zip(rows, rows[1:])]
        self.eye, self.body, self.legs, self.swing, self.speed = [], [], [], [], []
        eye, body, legs, swing = EYES, self.yaw[0], 0.0, 0.0
        for i, row in enumerate(rows):
            before = rows[max(0, i - 1)]["at"]
            dx, dz = row["at"][0] - before[0], row["at"][2] - before[2]
            moved = 0.0 if self.step[i] > JUMP else math.hypot(dx, dz)
            eye += ((EYES_SNEAKING if "C" in row["keys"] else EYES) - eye) * 0.5
            # As the game turns the body: towards the movement, at most 50 degrees off the head.
            goal = body
            if moved > 0.05:
                goal = math.degrees(math.atan2(dz, dx)) - 90.0
                if 95.0 < abs(wrap(self.yaw[i] - goal)) < 265.0:
                    goal -= 180.0
            body += wrap(goal - body) * 0.3
            body = self.yaw[i] - max(-50.0, min(50.0, wrap(self.yaw[i] - body)))
            swing += (min(1.0, moved * 4.0) - swing) * 0.4
            legs += swing
            self.eye.append(eye), self.body.append(body), self.legs.append(legs), self.swing.append(swing), self.speed.append(0.0 if self.step[i] > JUMP else self.step[i] * TICKS)
        for i in range(1, len(rows)):  # unwrap
            self.body[i] = self.body[i - 1] + wrap(self.body[i] - self.body[i - 1])
        self.heading = self.headings()

    def headings(self):
        """Where the camera behind looks: to the way two seconds around each tick, turned smoothly and early."""
        rows, count = self.rows, len(self.rows)
        raw = []
        for i in range(count):
            for reach in range(10, count + 10, 5):
                a, b = rows[max(0, i - reach)]["at"], rows[min(count - 1, i + reach)]["at"]
                if math.hypot(b[0] - a[0], b[2] - a[2]) >= 4.0:
                    raw.append(math.degrees(math.atan2(b[2] - a[2], b[0] - a[0])) - 90.0)
                    break
            else:
                raw.append(raw[-1] if raw else rows[0]["yaw"])
        for i in range(1, count):
            raw[i] = raw[i - 1] + wrap(raw[i] - raw[i - 1])
        weights = [math.exp(-(d / 9.0) ** 2 / 2) for d in range(-27, 28)]
        return [sum(w * raw[max(0, min(count - 1, i + d))] for w, d in zip(weights, range(-27, 28))) / sum(weights) for i in range(count)]

    def moment(self, tick):
        """Everything at a time between two ticks. A warp is a jump, as it is in the game."""
        i = max(0, min(len(self.rows) - 1, int(tick)))
        j = min(i + 1, len(self.rows) - 1)
        share = min(1.0, max(0.0, tick - i))
        a, b = self.rows[i], self.rows[j]
        line = lambda values: values[i] + (values[j] - values[i]) * share
        pick = lambda values, k: values[max(0, min(len(values) - 1, k))]
        curve = lambda values: cubic(pick(values, i - 1), values[i], values[j], pick(values, j + 1), share)
        at = a["at"] if self.step[j] > JUMP and j != i else tuple(p + (q - p) * share for p, q in zip(a["at"], b["at"]))
        window = [v for v, s in zip(self.speed[max(0, i - 4):i + 1], self.step[max(0, i - 4):i + 1]) if s <= JUMP]
        return dict(
            i=i, at=at, yaw=curve(self.yaw), pitch=max(-90.0, min(90.0, curve([row["pitch"] for row in self.rows]))), slot=a["slot"], keys=a["keys"],
            sneak="C" in a["keys"], eye=line(self.eye), body=line(self.body), legs=line(self.legs), swing=line(self.swing), heading=line(self.heading),
            speed=sum(window) / len(window) if window else 0.0)


def cubic(a, b, c, d, s):
    return b + 0.5 * s * (c - a + s * (2 * a - 5 * b + 4 * c - d + s * (3 * (b - c) + d - a)))
