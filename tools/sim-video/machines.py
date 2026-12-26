"""The machines: each has one warm drawing client (draw.sh) and takes the next piece of the video whenever it has room. The walk goes to the emptiest."""
import contextlib
import os
import queue
import shlex
import subprocess
import tarfile
import threading
import time

OPENS_WITHIN = 240  # seconds
REOPENED = 4
DRAW_MB = 3000
LIMIT = "$(awk '/^AnonPages|^MemAvailable/ { sum += $2 } END { print int(sum * 0.15 / 1024) }' /proc/meminfo)"  # megabytes left when earlyoom acts
AHEAD = 2  # pieces at a machine at the same time: one is drawn, one waits
SSH = ["ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=5", "-o", "ControlMaster=auto", "-o", "ControlPath=/tmp/xclipsen-show-%C", "-o", "ControlPersist=60"]


class Lost(Exception):
    pass


class Machine:
    def __init__(self, name, host, data, say):
        self.name, self.host, self.data, self.say = name, host, data, say
        self.jobs = os.path.join(data, "show-trip/client/jobs")
        self.opened, self.failed, self.drawn = threading.Event(), False, 0
        self.lock, self.again = threading.Lock(), REOPENED
        self.kept = 0  # megabytes that the drawing client leaves for the walk

    def run(self, script, **options):
        return subprocess.run([*SSH, self.host, "bash -c " + shlex.quote(script)] if self.host else ["bash", "-c", script], capture_output=True, **options)

    def free(self):
        """Megabytes until earlyoom acts."""
        with contextlib.suppress(OSError, ValueError):
            return int(self.run(f"echo $(( $(awk '/^MemAvailable/ {{ print int($2 / 1024) }}' /proc/meminfo) - {LIMIT} ))", text=True).stdout)
        return -1

    def send(self, *paths):
        """The same files at the same places there."""
        if self.host:
            sent = subprocess.run(["rsync", "-aR", "--exclude", "*.aot", "-e", shlex.join(SSH), *paths, f"{self.host}:/"], capture_output=True, text=True)
            if sent.returncode:
                raise Lost(sent.stderr.strip().splitlines()[-1])

    def start_walk(self, command, folder, megabytes):
        """The process of the walk. la's requests do not stand in line, and there is a third place that only they use; the memory must be there all the same."""
        slot = os.path.join(self.data, "tools/slot.sh")
        # Ends with the pipe to it: over ssh a signal would not get there.
        script = f"""mkdir -p {shlex.quote(folder)}; exec 3<&0; (cat <&3; kill $$) > /dev/null 2>&1 &
            export SLOT_FIRST=1 SLOTS=3 SLOT_MB=$(( {LIMIT} + {megabytes} )); slot={shlex.quote(slot)}; [ -x "$slot" ] || slot=
            exec $slot {shlex.join(command)} < /dev/null 3<&-"""
        return subprocess.Popen([*SSH, self.host, "bash -c " + shlex.quote(script)] if self.host else ["bash", "-c", script], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)

    def open(self, installation, island):
        """Starts the client, or finds it still open; the pieces wait for it."""
        self.wanted = installation, island
        try:
            self.start(installation, island)
        except (Lost, OSError, subprocess.SubprocessError) as error:
            self.failed = True
            self.say(f"{self.name} does not draw: {error}")
        self.opened.set()

    def start(self, installation, island):
        if self.host:
            regions = os.path.join(self.data, "islands", island)
            self.send(os.path.join(self.data, "show-trip/install", installation), regions, os.path.realpath(regions), os.path.join(self.data, "research/pathfinding/islands/cross", island + ".txt"))
        began, told = time.monotonic(), None
        while time.monotonic() - began < OPENS_WITHIN:
            answer = self.run(f"XCLIPSEN_DRAW_MB={DRAW_MB + self.kept} bash {self.data}/show-trip/install/{installation}/draw.sh {self.data} {installation} {island}", text=True)
            state = answer.stdout.strip()
            if answer.returncode or not state:
                raise Lost(answer.stderr.strip() or "draw.sh failed")
            if state == "started":
                began = time.monotonic()
            if state.split()[0] != told and state != "warm":
                self.say(f"{self.name}: drawing client {state}")
            told = state.split()[0]
            if state in ("started", "warm") and self.run(f"for i in $(seq 100); do [ -e {self.jobs}/ready ] && exit 0; sleep 0.2; done; exit 1").returncode == 0:
                self.say(f"{self.name}: drawing client open")
                return
            time.sleep(0 if state == "warm" else 3)
        raise Lost("the client does not open")

    def clear(self):
        """Takes back what this process still has in the queue."""
        self.run(f"rm -f {self.jobs}/*-{os.getpid()}-*.job")

    def reopen(self, error, seen):
        """The client is gone, mostly because the machine ran out of memory: a new one, or the one that the other piece has already asked for."""
        with self.lock:
            if self.again != seen:
                return
            self.again -= 1
            if self.again < 0:
                self.failed = True
            if not self.failed:
                self.say(f"{self.name}: {error}, opens a new one")
                self.open(*self.wanted)

    def draw(self, name, job, folder):
        """The pictures of one piece, unpacked into `folder`."""
        sent = self.run(f"cat > {self.jobs}/{name}.tmp && mv {self.jobs}/{name}.tmp {self.jobs}/{name}.job", input=job.encode())
        if sent.returncode:
            raise Lost("the client is gone")
        done = self.run(f"cd {self.jobs} && while [ ! -e {name}.done ]; do [ -e {name}.job ] || [ -e {name}.taken ] || exit 1; kill -0 $(cat ../pid) || exit 1; sleep 0.1; done && tar -cf - -C {name}.frames . && rm -rf {name}.*")
        if done.returncode:
            raise Lost("the client is gone")
        packed = os.path.join(folder, name + ".tar")
        with open(packed, "wb") as handle:
            handle.write(done.stdout)
        with tarfile.open(packed) as archive:
            archive.extractall(folder, filter="data")
        os.remove(packed)
        self.drawn += job.count("\nshot ")


class Drawing:
    """Pieces in their order of need, drawn by all machines together."""

    def __init__(self, machines, say):
        self.machines, self.say, self.waiting, self.count = machines, say, queue.PriorityQueue(), 0
        for machine in machines:
            for _ in range(AHEAD):
                threading.Thread(target=self.work, args=(machine,), daemon=True).start()

    def add(self, urgency, name, job, folder, done):
        """Calls `done` with None once the pictures are in the folder, or with what went wrong."""
        self.count += 1
        self.waiting.put((urgency, self.count, name, job, folder, done))
        if all(machine.failed for machine in self.machines):
            self.give_up()

    def work(self, machine):
        machine.opened.wait()
        while not machine.failed:
            piece = self.waiting.get()
            urgency, count, name, job, folder, done = piece
            seen = machine.again
            try:
                if not machine.failed:
                    machine.draw(f"{urgency}-{count:04d}-{name}", job, folder)
                    done(None)
                    continue
            except (Lost, OSError, tarfile.TarError) as error:
                self.waiting.put(piece)
                machine.reopen(error, seen)
                continue
            self.waiting.put(piece)
        if all(other.failed for other in self.machines):
            self.give_up()

    def give_up(self):
        while not self.waiting.empty():
            self.waiting.get()[-1]("no machine is left to draw")
