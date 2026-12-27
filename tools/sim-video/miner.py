"""One or two runs of a mining bot as a video, side by side: through his eyes on top, from behind below. Started by scripts/show-miner.sh, which says how."""
import argparse
import bisect
import concurrent.futures
import importlib.util
import math
import multiprocessing
import os
import shutil
import subprocess
import time

from PIL import Image, ImageDraw

import build
import compose
import shots
import show
import trips
from camera import Camera
from compose import BACK, F, GRAY, H, W, WHITE, YELLOW, font, number, pill
from terrain import Terrain

FPS = 30
PIECE = 30
GAP = 4
HEAD = 64
COLUMN = (W - GAP) // 2
EYES, BEHIND = (COLUMN, 446), (COLUMN, 276)  # sizes of the two pictures of a run
BEHIND_AT = HEAD + EYES[1] + GAP
FOOT = BEHIND_AT + BEHIND[1]
DRILL = 1  # the slot that SimVideo puts it in
KEYS = ((1, "W"), (2, "S"), (4, "A"), (8, "D"), (16, "J"), (32, "C"))
MEGABYTES = 21.0
VALUES = (("Blöcke pro Minute", "mined_per_min", 0, ""), ("Füße in Bewegung", "moving", 0, " %"), ("Kamera steht", "cam_rest", 0, " %"))


def replay():
    """The reader of the logs of the mining bots."""
    spec = importlib.util.spec_from_file_location("miner_replay", os.path.join(build.ROOT, "scripts/miner-replay.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def options():
    parser = argparse.ArgumentParser(prog="scripts/show-miner.sh", description=__doc__)
    parser.add_argument("log", nargs="+", help="client.log of one or two runs of the mining simulation, the old one first")
    parser.add_argument("--label", action="append", default=[], help="what stands above a run (default: heute, neu)")
    parser.add_argument("--from", dest="start", type=float, default=30, help="second of the run the video begins at (default 30)")
    parser.add_argument("--seconds", type=float, default=20, help="length of the video (default 20)")
    parser.add_argument("--island", default="dwarven_mines", help="a map of data/cross-walks (default dwarven_mines)")
    parser.add_argument("--out", help="default: data/videos/miner-<time>.mp4")
    parser.add_argument("--alone", action="store_true", help="draw on this machine only")
    parser.add_argument("--keep", action="store_true", help="keep the pictures")
    chosen = parser.parse_args()
    if len(chosen.log) > 2:
        parser.error("two runs at most")
    return chosen


class MinerTrip(trips.Trip):
    """The part of a miner's run that is shown, as a trip: a row per tick. The look has many samples in a tick."""

    def __init__(self, run, start, ticks):
        cam = [row for row in run.cam if start - 1 <= row[0] <= start + ticks + 1]
        if not cam:
            raise SystemExit(f"the run has no CAM lines from tick {start} on")
        self.start, self.events, self.outcome = cam[0][0], [], "cut_off"
        self.times = [sample[0] for sample in run.samples]
        self.looks = [run.samples[0][1]]
        for sample in run.samples[1:]:
            self.looks.append(self.looks[-1] + trips.wrap(sample[1] - self.looks[-1]))
        self.tilts = [sample[2] for sample in run.samples]
        self.rows = []
        for tick, _, x, y, z, ground, sneak, keys in cam:
            pressed = "".join(letter for bit, letter in KEYS if keys & bit) + ("C" if sneak and not keys & 32 else "")
            yaw, pitch = self.look(tick)
            row = dict(at=(x, y - (trips.EYES_SNEAKING if sneak else trips.EYES), z), yaw=yaw, pitch=pitch, keys=pressed, phase="", slot=DRILL, ground=ground, hp=20.0)
            while len(self.rows) <= tick - self.start:  # a tick without a line stands still
                self.rows.append(dict(row, t=self.start + len(self.rows)))
        self.length = len(self.rows)
        self.goal = self.asked = self.rows[-1]["at"]
        self.prepare()

    def look(self, tick):
        """Yaw (without jumps) and pitch at a time of the run."""
        i = max(1, min(len(self.times) - 1, bisect.bisect_left(self.times, tick)))
        share = max(0.0, min(1.0, (tick - self.times[i - 1]) / max(1e-6, self.times[i] - self.times[i - 1])))
        return tuple(values[i - 1] + (values[i] - values[i - 1]) * share for values in (self.looks, self.tilts))

    def headings(self):
        """He looks along the wall in front of him and walks beside it: the camera behind keeps the middle of all his looks."""
        middle = sum(self.yaw) / len(self.yaw)
        return [middle] * len(self.rows)

    def moment(self, tick):
        moment = super().moment(tick)
        moment["yaw"], moment["pitch"] = self.look(self.start + tick)
        return moment


def changes(run, trip):
    """The blocks that change up to the end of the trip: (tick, x, y, z, block). Of those before it only the last of a place."""
    before, during = {}, []
    for tick, x, y, z, block in run.blocks:
        at = tick - trip.start
        if at <= 0:
            before[x, y, z] = block
        elif at < trip.length:
            during.append((at, x, y, z, block))
    return [(-1, *place, block) for place, block in before.items()] + during


class Column:
    """One run: what is drawn of it, and what stands beside the pictures."""

    def __init__(self, story, values, label, chosen):
        run = story.run
        self.label, self.values, self.seconds = label, values, run.ticks / trips.TICKS
        self.trip = MinerTrip(run, run.start + round(chosen.start * trips.TICKS), round(chosen.seconds * trips.TICKS))
        self.changes = changes(run, self.trip)
        self.camera = Camera(Terrain(os.path.join(show.DATA, "cross-walks", chosen.island), [row["at"] for row in self.trip.rows]), self.trip)

    def job(self, pictures):
        until = pictures[-1][1]
        return shots.job(self.trip, self.camera, pictures, 1, (BEHIND, EYES), [change for change in self.changes if change[0] <= until])

    def note(self):
        """What the page needs, without the map: it goes to another process."""
        return self.label, [(name, number(self.values[key], digits) + unit if self.values.get(key) is not None else "-") for name, key, digits, unit in VALUES], self.trip


def picture(notes, folders, n, tick):
    page = Image.new("RGB", (W, H), BACK)
    draw = ImageDraw.Draw(page, "RGBA")
    for place, ((label, values, trip), folder) in enumerate(zip(notes, folders)):
        left = place * (COLUMN + GAP)
        moment = trip.moment(tick)
        page.paste(Image.open(os.path.join(folder, shots.name(n, True))), (left, HEAD))
        page.paste(Image.open(os.path.join(folder, shots.name(n))), (left, BEHIND_AT))
        draw.text((left + COLUMN / 2, HEAD / 2), label, font=font(46, True), fill=YELLOW if place else WHITE, anchor="mm")
        pill(draw, left + 10, HEAD + 8, "seine Sicht", GRAY, size="small")
        pill(draw, left + 10, BEHIND_AT + 8, "von hinten", GRAY, size="small")
        compose.keys(draw, left + 10, FOOT + 4, moment["keys"])
        for at, (name, value) in enumerate(values):
            x = left + 356 + at * 150
            draw.text((x, FOOT + 16), name, font=font(15), fill=GRAY)
            draw.text((x, FOOT + 40), value, font=F["big"], fill=WHITE)
    return page


def part(notes, folders, out, pictures, megabytes):
    """A piece of the video from the pictures (number, tick) of every run."""
    rate = int(min(12000, megabytes * 8000))
    encoder = subprocess.Popen(["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-", "-c:v", "libx264", "-preset", "veryfast", "-crf", "22",
                                "-maxrate", f"{rate}k", "-bufsize", f"{2 * rate}k", "-pix_fmt", "yuv420p", "-threads", "2", out], stdin=subprocess.PIPE)
    for n, tick in pictures:
        encoder.stdin.write(picture(notes, folders, n, tick).tobytes())
    encoder.stdin.close()
    if encoder.wait():
        raise SystemExit("ffmpeg failed")
    return out


def film(chosen):
    os.makedirs(show.STORE, exist_ok=True)
    work = os.path.join(show.STORE, "work", f"{int(time.time())}-{os.getpid()}")
    os.makedirs(work)
    if not chosen.keep:
        show.at_end.append(lambda: shutil.rmtree(work))
    reader, labels = replay(), chosen.label + ["Heute", "Neu"][len(chosen.label):]
    if len(chosen.log) == 1 and not chosen.label:
        labels = ["Auto Miner"]
    columns = []
    for log, label in zip(chosen.log, labels):
        story = reader.load(log, None, None)
        columns.append(Column(story, reader.numbers(story), label, chosen))
    last = min(column.trip.length for column in columns) - 1
    count = min(math.floor(last * FPS / trips.TICKS), round(chosen.seconds * FPS))
    pictures = [(n, n * trips.TICKS / FPS) for n in range(count)]
    pieces = [pictures[start:start + PIECE] for start in range(0, count, PIECE)]
    installation = build.installation(show.STORE, show.say)
    machines = show.own_machines(chosen.alone)
    show.open_all(machines, installation, chosen.island)
    drawing = show.Drawing(machines, show.say)
    pool = concurrent.futures.ProcessPoolExecutor(show.COMPOSERS, mp_context=multiprocessing.get_context("spawn"), initializer=show.end_with_parent)
    drawn = []
    for number_, piece in enumerate(pieces):
        for side, column in enumerate(columns):
            future, folder = concurrent.futures.Future(), os.path.join(work, f"{side}-{number_:03d}")
            os.makedirs(folder)
            drawing.add(1, f"{os.getpid()}-{side}-{number_:03d}", column.job(piece), folder,
                        lambda error, future=future, folder=folder: future.set_exception(SystemExit(error)) if error else future.set_result(folder))
            drawn.append(future)
    out = chosen.out or os.path.join(show.DATA, "videos", f"miner-{time.strftime('%Y%m%d-%H%M%S')}.mp4")
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    notes = [column.note() for column in columns]
    with show.Step(f"draw and lay out {count} pictures of {len(columns)} runs"):
        parts = []
        for number_, piece in enumerate(pieces):
            folders = [future.result() for future in drawn[number_ * len(columns):(number_ + 1) * len(columns)]]
            parts.append(pool.submit(part, notes, folders, os.path.join(work, f"{number_:03d}.mp4"), piece, MEGABYTES * FPS / count))
        parts = [future.result() for future in parts]
    compose.join(parts, out)
    middle = picture(notes, [os.path.join(work, f"{side}-000") for side in range(len(columns))], *pictures[min(len(pictures), PIECE) // 2])
    middle.save(out[:-4] + ".png")
    print(out)


if __name__ == "__main__":
    show.main(lambda: film(options()))
