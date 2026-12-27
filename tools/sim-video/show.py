"""One way through an island as a video: walked by the mod of any commit, drawn by the real game. Started by scripts/show-trip.sh, which says how."""
import argparse
import concurrent.futures
import contextlib
import glob
import math
import multiprocessing
import os
import re
import shutil
import signal
import socket
import statistics
import subprocess
import sys
import threading
import time
import traceback

import build
import compose
import shots
import trips
from camera import Camera
from machines import Drawing, Machine
from terrain import Terrain

MAIN = os.path.dirname(build.git("rev-parse", "--path-format=absolute", "--git-common-dir"))
DATA = os.path.join(MAIN, "data")
STORE = os.path.join(DATA, "show-trip")
LISTS = os.path.join(DATA, "research/pathfinding/islands/cross")
REPO_LISTS = "src/testmod/resources/xclipsen_testmod_trips"
HELPER = "onecom"
PIECE = 40  # pictures of a piece: small enough to share out, long enough for the jump at its start not to matter
LOOKS = 8
LONGEST = 45  # seconds of a video, unless --speed says otherwise: the pictures are what takes the time
WALK_MB = 1500
COMPOSERS = 4
BROKEN = re.compile(r"NoSuch(Method|Field)Error|NoClassDefFoundError|AbstractMethodError|IncompatibleClassChangeError|ClassNotFoundException")

began = time.monotonic()
steps, told = [], threading.Lock()
at_end = []  # what to do when it ends, however it ends


def say(text):
    with told:
        print(f"[{time.monotonic() - began:5.0f} s] {text}", file=sys.stderr, flush=True)


class Step:
    """Times a part of the work for the table at the end; parts run beside each other."""

    def __init__(self, name):
        self.name = name

    def __enter__(self):
        self.start = time.monotonic()

    def __exit__(self, *_):
        steps.append((self.name, self.start - began, time.monotonic() - began))
        say(f"{self.name}: {time.monotonic() - self.start:.0f} s")


def options():
    parser = argparse.ArgumentParser(prog="scripts/show-trip.sh", description=__doc__)
    parser.add_argument("island", help="a list in " + REPO_LISTS + " or data/research/pathfinding/islands/cross")
    parser.add_argument("way", nargs="+", metavar="place", help="start and goal as x,y,z, or the number of a listed trip like 90a")
    parser.add_argument("--aotv", choices=("no", "yes", "both"), help="with warps (default: as the list says, else no)")
    parser.add_argument("--ref", default="origin/main", help="branch or commit whose walker walks; . is the working tree (default origin/main)")
    parser.add_argument("--runs", type=int, default=5, help="so many walks, each with other disturbances; the median one is shown (default 5)")
    parser.add_argument("--profile", default="p1", help="the player: p1 (default), p1b, p2, p4 to p8 (docs/testing.md)")
    parser.add_argument("--speed", type=float, help=f"the video runs so many times as fast as the trip (default 1, more for a trip over {LONGEST} s)")
    parser.add_argument("--client", action="store_true", help="record in the real game instead of offline: slow, waits for the Gradle lock, only with --ref .")
    parser.add_argument("--log", help="draw what this log of the simulation holds instead of walking")
    parser.add_argument("--alone", action="store_true", help="draw on this machine only")
    parser.add_argument("--keep", action="store_true", help="keep pictures, logs and pieces")
    chosen = parser.parse_args()
    if chosen.client and chosen.ref != ".":
        parser.error("--client records the working tree: check the commit out there and add --ref .")
    return chosen


def listed(island, number, ref):
    """Start, goal and foot of a trip of the lists."""
    texts = []
    try:
        texts.append(open(os.path.join(build.ROOT, REPO_LISTS, island + ".txt"), encoding="utf-8").read() if ref == "." else build.git("show", f"{ref}:{REPO_LISTS}/{island}.txt"))
    except (OSError, subprocess.CalledProcessError):
        pass
    texts += [open(path, encoding="utf-8").read() for path in (os.path.join(LISTS, folder, island + ".txt") for folder in ("", "extra")) if os.path.exists(path)]
    for text in texts:
        for line in text.splitlines():
            cells = [cell.strip() for cell in line.split("|")]
            if len(cells) == 8 and cells[1] == number:
                return cells[3], cells[4], "foot" in cells[6].split()
    raise SystemExit(f"there is no trip {number} on {island}")


class Runs:
    """The walks of one player: which of them is shown, and what to say about all."""

    def __init__(self, log, profile):
        self.log, self.trips, self.skipped = log, [], None
        with open(log, encoding="utf-8", errors="replace") as handle:
            text = handle.read()
        if match := re.search(r"TRIP \S+ skipped: (.*)", text):
            raise SystemExit(f"no walk: {match[1]}")
        self.moved = [f"{match[1]} {match[2]} is no place to stand, took {match[3]}" for match in {m[0]: m for m in re.finditer(r"PLACE (start|goal) asked=(\S+) taken=(\S+)", text)}.values()]
        self.trips = [trips.Trip(log, name, profile) for name in dict.fromkeys(re.findall(r"TRIP (\S+) begin", text))]
        self.trips = [trip for trip in self.trips if trip.outcome != "cut_off"]
        if not self.trips:
            raise SystemExit(f"no finished walk in {log}")
        self.arrived = sorted((trip for trip in self.trips if trip.outcome == "arrived"), key=lambda trip: trip.length)
        # The middle one, of two the slower. If none arrives, the one that came nearest.
        self.shown = self.arrived[len(self.arrived) // 2] if self.arrived else min(self.trips, key=lambda trip: trip.short)

    def line(self):
        many, seconds = len(self.trips), [trip.length / trips.TICKS for trip in self.arrived]
        each = lambda count: "/".join(str(count(trip)) for trip in self.trips)
        text = f"arrived {len(self.arrived)} of {many}"
        if seconds:
            text += f", {statistics.median(seconds):.1f} s (best {min(seconds):.1f}, worst {max(seconds):.1f})"
        text += f", stops {each(lambda trip: sum(tick > 1 for tick, _ in trip.stops()))}, falls {each(lambda trip: trip.falls())}, shown: run {self.trips.index(self.shown) + 1}"
        if self.arrived:
            return text + (" (median)" if len(self.arrived) > 2 else "")
        at = self.shown.rows[-1]["at"]
        return text + f" (came nearest: {self.shown.short:.0f} blocks short), ended {self.shown.outcome} at {at[0]:.0f},{at[1]:.0f},{at[2]:.0f} after {self.shown.length / trips.TICKS:.0f} s"


def flat(island):
    """The name of the island's map: some lists share one."""
    return os.path.basename(os.path.realpath(os.path.join(DATA, "islands", island)))


def heard(stream):
    """What a process says besides its answers; what it waits for is worth knowing at once."""
    lines = []
    for line in stream:
        lines.append(line.rstrip())
        if line.startswith("waiting"):
            say("walk: " + lines[-1])
    return lines


def walk(chosen, places, profiles, installation, work, machine, ready):
    """Walks offline on this machine; calls `ready(profile, log)` as soon as all walks of a player are there."""
    out, pads, regions = os.path.join(work, "out"), os.path.join(DATA, "research/pathfinding/islands/pads.csv"), os.path.join(DATA, "islands", chosen.island)
    known = [regions, os.path.realpath(regions), os.path.join(LISTS, chosen.island + ".txt"), pads, *glob.glob(os.path.join(DATA, "cross-walks", flat(chosen.island) + ".*"))]
    for whole in (False, True):
        with Step("compile the walker"):
            classes = build.walker(STORE, installation, None if chosen.ref == "." else chosen.ref, say, whole)
        command = [*build.java(installation), "-cp", ":".join([*build.libraries(installation), os.path.join(classes, "classes")]), "de.xclipsen.ircbridge.automation.travel.cross.CrossMain", f"maps={DATA}/islands", f"terrain={DATA}/cross-walks",
                   f"lists={LISTS}", f"pads={pads}", f"out={out}", f"islands={chosen.island}", "places=" + ";".join(places), "profiles=" + ",".join(profiles),
                   f"seeds={chosen.runs}", f"threads={min(chosen.runs, 6)}", "trace=1"]
        with Step(f"walk on {machine.name}"):
            machine.send(classes, installation, *known)
            process = machine.start_walk(command, out, WALK_MB)
            at_end.append(process.stdin.close)
            if machine.host:
                at_end.append(lambda: machine.run(f"rm -rf {out}; rmdir {work}"))
            errors = concurrent.futures.ThreadPoolExecutor(1).submit(heard, process.stderr)
            current, count, logs, failed = None, {}, {}, []
            finished = lambda: current and count[current] == chosen.runs and (logs[current].flush(), ready(current, logs[current].name))
            for line in process.stdout:
                if match := trips.START.search(line):
                    if not current:
                        say("walk: the first one is there")
                        machine.kept = 0
                    if match[1] != current:
                        finished()
                        current = match[1]
                        count[current], logs[current] = 0, open(os.path.join(work, current + ".log"), "w", encoding="utf-8")
                    count[current] += 1
                if line.startswith("ERROR"):
                    failed.append(line.strip())
                elif current:
                    logs[current].write(line)
            if not failed and not process.wait():
                finished()
                threading.Thread(target=machine.run, args=(f"[ -e {installation}/walk.aot ] || {{ {build.training(installation)}; }}",), daemon=True).start()
                return
        if whole or not any(BROKEN.search(line) for line in failed):
            raise SystemExit("\n".join(failed[:3] or errors.result()[-5:]) or "the walks ended without a word")
        say("the pieces of the compiled walker do not fit together, compiles all of it")


def record(chosen, places, profiles, work, ready):
    """Walks in the real game, through the simulation's own script."""
    lists = os.path.join(work, "lists")
    os.makedirs(lists)
    head = next(line for line in open(os.path.join(LISTS, chosen.island + ".txt"), encoding="utf-8") if line.startswith("island"))
    for profile in profiles:
        foot = not profile.endswith("w")
        build.write(os.path.join(lists, chosen.island + ".txt"), f"{head}\n{chosen.island} | 1 | shown | {places[0]} | {places[1]} | shown | {'foot' if foot else '-'} | -\n")
        label = f"show-trip-{os.getpid()}-{profile}"
        with Step("record in the game"):
            subprocess.run([os.path.join(build.ROOT, "scripts/sim-travel.sh"), chosen.island, "1"], stdout=sys.stderr, check=True,
                           env={**os.environ, "XCLIPSEN_TRIP_DIR": lists, "XCLIPSEN_TRIP_PROFILE": profile.removesuffix("w").upper(), "XCLIPSEN_TRIP_REPEATS": str(chosen.runs), "XCLIPSEN_TRIP_LABEL": label})
        ready(profile, os.path.join(build.ROOT, "build/sim-autotest", f"{label}-{chosen.island}", "client.log"))


class Video:
    """From the log of the walks to the file."""

    def __init__(self, chosen, commit, profile, log, work, drawing, urgency, pool):
        self.chosen, self.work, self.drawing, self.urgency, self.pool = chosen, os.path.join(work, profile), drawing, urgency, pool
        self.foot = not profile.endswith("w")
        self.runs = Runs(log, profile if not chosen.client and not chosen.log else profile.removesuffix("w"))
        for text in self.runs.moved:
            say(text)
        self.trip = trip = self.runs.shown
        say(f"{'on foot' if self.foot else 'with AOTV'}: {self.runs.line()}")
        os.makedirs(self.work)
        with Step("camera"):
            self.terrain = Terrain(os.path.join(DATA, "cross-walks", flat(chosen.island)), [row["at"] for row in trip.rows] + [trip.goal])
            self.camera = Camera(self.terrain, trip)
        ends = [",".join(str(int(value // 1)) for value in place) for place in (trip.rows[0]["at"], trip.asked)]
        self.out = os.path.join(DATA, "videos", f"{chosen.island}-{ends[0]}-{ends[1]}-{'foot' if self.foot else 'aotv'}{'' if trip.offline else '-client'}-{commit}.mp4")
        os.makedirs(os.path.dirname(self.out), exist_ok=True)
        many, place = len(self.runs.trips), self.runs.trips.index(trip) + 1
        which = f"Lauf {place} von {many}" + (" (der mittlere)" if len(self.runs.arrived) > 2 else "" if self.runs.arrived else " (kam am nächsten heran)")
        self.pace = chosen.speed or max(1.0, math.ceil(2 * trip.length / trips.TICKS / LONGEST) / 2)
        fast = "" if self.pace == 1 else f"  ·  {self.pace:g}-mal so schnell".replace(".", ",")
        drove = "offline gerechnet, nicht im Spiel gelaufen" if trip.offline else "im Spiel aufgenommen"
        self.page = compose.Page(trip, self.terrain, self.camera, f"{chosen.island.replace('_', ' ').title()}: {ends[0]} nach {ends[1]}, {'zu Fuß' if self.foot else 'mit AOTV'}", f"{which}  ·  {drove}  ·  Stand {commit}{fast}", self.pace)

    def make(self):
        self.look()
        step, last = self.pace * trips.TICKS / shots.FPS, len(self.trip.rows) - 1
        pictures = [(n, min(n * step, last)) for n in range(math.ceil(last / step) + 1)]
        pieces = [pictures[start:start + PIECE] for start in range(0, len(pictures), PIECE)]
        self.megabytes = compose.MEGABYTES / ((len(pictures) + 2 * compose.STANDS) / shots.FPS)
        with Step(f"draw and lay out {len(pictures)} pictures"):
            made = [self.piece(number, piece, len(pieces)) for number, piece in enumerate(pieces)]
            parts = [future.result() for future in made]
        with Step("join"):
            compose.join(parts, self.out)
        return self.out

    def drawn(self, name, pictures, urgency, small=shots.SMALL_EVERY):
        """The folder with the pictures, as soon as a machine has drawn them."""
        future, folder = concurrent.futures.Future(), os.path.join(self.work, name)
        os.makedirs(folder)
        self.drawing.add(urgency, f"{os.getpid()}-{name}", shots.job(self.trip, self.camera, pictures, small), folder, lambda error: future.set_exception(SystemExit(error)) if error else future.set_result(folder))
        return future

    def look(self):
        last = len(self.trip.rows) - 1
        pictures = [(n, last * n / (LOOKS - 1)) for n in range(LOOKS)]
        futures = [self.drawn(f"look{half}", pictures[half * LOOKS // 2:(half + 1) * LOOKS // 2], 0, 0) for half in (0, 1)]

        def done():
            folder = os.path.join(self.work, "look0")
            for future in futures:
                for path in glob.glob(future.result() + "/*.jpg"):
                    if os.path.dirname(path) != folder:
                        shutil.move(path, folder)
            compose.sheet(folder, pictures, self.out[:-4] + ".png")
            say(f"first look: {self.out[:-4]}.png")
            steps.append(("first look", 0, time.monotonic() - began))
        threading.Thread(target=done, daemon=True).start()

    def piece(self, number, pictures, count):
        result = concurrent.futures.Future()

        def laid_out(future):
            if error := future.exception():
                result.set_exception(error)
                return
            part = self.pool.submit(self.page.part, future.result(), os.path.join(self.work, f"{number:03d}.mp4"), pictures, number == 0, number == count - 1, self.megabytes)
            part.add_done_callback(lambda done: result.set_exception(done.exception()) if done.exception() else result.set_result(done.result()))
        self.drawn(f"{number:03d}", pictures, self.urgency).add_done_callback(laid_out)
        return result


def main(work):
    """Does the work and leaves nothing behind that still runs, whatever ends it."""
    signal.signal(signal.SIGTERM, lambda *_: sys.exit("ended from outside"))
    code = 1
    try:
        work()
        code = 0
    except SystemExit as end:
        code = end.code if isinstance(end.code, int) else 1
        if code == 1:
            print(end.code, file=sys.stderr)
    except BaseException:
        traceback.print_exc()
    for tidy in at_end:
        with contextlib.suppress(Exception):
            tidy()
    sys.stdout.flush()
    os._exit(code)


def end_with_parent():
    """In a process of the pool: main() leaves without a word to it, and a kill gives none either."""
    threading.Thread(target=lambda: (multiprocessing.parent_process().join(), os._exit(0)), daemon=True).start()


def own_machines(alone):
    here = socket.gethostname()
    machines = [Machine(here, None, DATA, say)] + ([Machine(HELPER, HELPER, DATA, say)] if here != HELPER and not alone else [])
    at_end.extend(machine.clear for machine in machines)
    return machines


def open_all(machines, installation, island):
    """Opens the drawing clients beside whatever comes next."""
    def work():
        with Step("open the drawing clients"):
            openings = [threading.Thread(target=machine.open, args=(os.path.basename(installation), island)) for machine in machines]
            for opening in openings:
                opening.start()
            for opening in openings:
                opening.join()
    threading.Thread(target=work, daemon=True).start()


def show(chosen):
    os.makedirs(STORE, exist_ok=True)
    if chosen.ref != ".":
        subprocess.run(["git", "-C", build.ROOT, "fetch", "-q"], check=False)
    commit = build.git("rev-parse", "--short=8", "HEAD" if chosen.ref == "." else chosen.ref)
    if chosen.ref == "." and build.git("status", "--porcelain", "--untracked-files=no"):
        commit += "+"
    if len(chosen.way) == 1:
        *places, foot = listed(chosen.island, chosen.way[0], chosen.ref)
        aotv = chosen.aotv or ("no" if foot else "yes")
    elif len(chosen.way) == 2 and all(re.fullmatch(r"-?\d+,-?\d+,-?\d+", place) for place in chosen.way):
        places, aotv = chosen.way, chosen.aotv or "no"
    else:
        raise SystemExit("the way is a start and a goal as x,y,z or the number of a listed trip")
    if not os.path.exists(os.path.join(LISTS, chosen.island + ".txt")):
        raise SystemExit(f"there is no island {chosen.island}: " + ", ".join(sorted(name[:-4] for name in os.listdir(LISTS) if name.endswith(".txt"))))
    profiles = {"no": [chosen.profile], "yes": [chosen.profile + "w"], "both": [chosen.profile, chosen.profile + "w"]}[aotv]
    work = os.path.join(STORE, "work", f"{int(time.time())}-{os.getpid()}")
    os.makedirs(work)
    if not chosen.keep:
        at_end.append(lambda: shutil.rmtree(work))
    installation = build.installation(STORE, say)
    machines = own_machines(chosen.alone)
    walker = max(machines, key=Machine.free)
    if not chosen.log and not chosen.client:
        walker.kept = WALK_MB
    open_all(machines, installation, chosen.island)
    drawing, results = Drawing(machines, say), {}
    # One after the other lays its film out, all of them share the machines.
    makers = concurrent.futures.ThreadPoolExecutor(2)
    pool = concurrent.futures.ProcessPoolExecutor(COMPOSERS, mp_context=multiprocessing.get_context("spawn"), initializer=end_with_parent)

    def ready(profile, log):
        def make():
            video = Video(chosen, commit, profile, log, work, drawing, 1 + profiles.index(profile), pool)
            return video.runs, video.make()
        results[profile] = makers.submit(make)
    if chosen.log:
        for profile in profiles:
            ready(profile, chosen.log)
    elif chosen.client:
        record(chosen, places, profiles, work, ready)
    else:
        walk(chosen, places, profiles, installation, work, walker, ready)
    for profile, result in results.items():
        runs, out = result.result()
        print(f"{chosen.island} {'with AOTV' if profile.endswith('w') else 'on foot'}, {commit}: {runs.line()}\n{out}", flush=True)
    for name, start, end in sorted(steps, key=lambda step: step[1]):
        say(f"  {name:34} {start:4.0f} to {end:4.0f} s")
    say(f"  drawn: {', '.join(f'{machine.name} {machine.drawn}' for machine in machines)}")


if __name__ == "__main__":
    main(lambda: show(options()))
