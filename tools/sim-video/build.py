"""What a video needs before the first picture: the drawing installation and the walker of a commit, both kept on disk in data/show-trip."""
import contextlib
import fcntl
import glob
import hashlib
import io
import json
import os
import re
import shlex
import shutil
import subprocess
import tarfile
import time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TRAVEL = "src/test/kotlin/de/xclipsen/ircbridge/automation/travel/"
TESTMOD = "src/testmod/kotlin/de/xclipsen/testmod/"
# What the pictures depend on. The rest of the mod may be older: it is only there because the game starts with it.
DRAWING = [TESTMOD + name for name in ("SimVideo.kt", "AutoTest.kt", "mixin/SimVideoMixins.kt", "mixin/MinecraftRenderFrameMixin.kt", "mixin/SkipWorldRenderingMixins.kt")] + ["src/testmod/resources/xclipsen_testmod.mixins.json", "tools/sim-video/draw.sh"]
JAVA = ["java", "-Xmx1200m", "-XX:+UseSerialGC", "--add-opens", "java.base/java.lang=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow"]
GRADLE_LOCK = "/tmp/xclipsen-gradle.lock"
KOTLIN_LOCK = "/tmp/xclipsen-kotlinc.lock"
KOTLIN_MB = 1700


def git(*arguments):
    return subprocess.run(["git", "-C", ROOT, *arguments], check=True, capture_output=True, text=True).stdout.strip()


def digest(*parts):
    return hashlib.sha256(b"\0".join(part if isinstance(part, bytes) else part.encode() for part in parts)).hexdigest()[:12]


def utf8(text):
    """A name as it stands in a class file."""
    return b"\x01" + len(text.encode()).to_bytes(2, "big") + text.encode()


def content(path):
    with open(path, "rb") as handle:
        return handle.read()


@contextlib.contextmanager
def locked(path, say, megabytes=None):
    """Waits for the lock; with `megabytes` only as long as there is not so much memory to spare beside whoever has it."""
    with open(path, "a") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            if not megabytes or not spare(megabytes):
                say(f"waits for {path}")
            if not megabytes:
                fcntl.flock(handle, fcntl.LOCK_EX)
            while megabytes and not spare(megabytes):
                with contextlib.suppress(BlockingIOError):
                    fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    break
                time.sleep(1)
        yield


def spare(megabytes):
    """Whether so much is left before earlyoom acts (draw.sh)."""
    memory = dict(re.findall(r"(\w+):\s+(\d+) kB", open("/proc/meminfo", encoding="ascii").read()))
    return int(memory["MemAvailable"]) > (int(memory["MemAvailable"]) + int(memory["AnonPages"])) * 0.15 + megabytes * 1024


# The drawing installation: a whole copy of what Gradle would start, so that no video waits for a build or for the lock.

KOTLINC = """allprojects { afterEvaluate { project ->
	if (project == project.rootProject) project.tasks.register("printKotlinCompiler") {
		def lists = ["kotlinCompilerClasspath", "compileClasspath"].collect { project.configurations.getByName(it) }
		def target = new File(System.getProperty("kotlinCompiler"))
		doLast { target.text = lists.collect { it.files.collect { file -> file.absolutePath }.join("\\n") }.join("\\n\\n") }
	}
} }
"""


def installation(store, say):
    versions = "\n".join(line for line in open(os.path.join(ROOT, "gradle.properties"), encoding="utf-8") if re.match(r"(minecraft|loader|fabric|loom|kotlin|hypixel)\w*_version", line))
    key = digest(versions, KOTLINC, *(content(os.path.join(ROOT, path)) for path in DRAWING))
    home = os.path.join(store, "install", key)
    if os.path.exists(home):
        return home
    with locked(os.path.join(store, "install.lock"), say):
        if not os.path.exists(home):
            say("builds the drawing installation, only after a change of the tool")
            install(home, say)
    return home


def install(home, say):
    work = os.path.join(ROOT, "build/show-trip")
    os.makedirs(work, exist_ok=True)
    with open(os.path.join(work, "kotlinc.gradle"), "w", encoding="utf-8") as handle:
        handle.write(KOTLINC)
    launch, kotlinc = os.path.join(work, "launch"), os.path.join(work, "kotlinc")
    with locked(GRADLE_LOCK, say):
        subprocess.run(["./gradlew", "-q", "--console=plain", "-I", os.path.join(work, "kotlinc.gradle"), f"-DkotlinCompiler={kotlinc}", "runTestmodAuto", "printKotlinCompiler", "-PskipUpload",
                        f"-PtestmodAutoLaunchFile={launch}", f"-PtestmodAutoRunDir={work}/run", "-PtestmodAutoXmx=1200m", "-PtestmodAutoGraphicsBackend=OPENGL", "-PautotestScenario=travel",
                        "-PtestmodWorld=travel_@ISLAND@", "-PtestmodBobbyRegionDir=@REGIONS@", "-PautotestRenderWorld=true"], cwd=ROOT, check=True)
        new = home + ".new"
        shutil.rmtree(new, ignore_errors=True)
        for name in ("jars", "classes", "main", "compile"):
            os.makedirs(os.path.join(new, name))
        arguments = open(launch, encoding="utf-8").read().split("\0")
        listed = next(argument[1:] for argument in arguments if argument.startswith("@"))
        config = next(argument.split("=", 1)[1] for argument in arguments if argument.startswith("-Dfabric.dli.config="))
        moved = {}
        for place, path in enumerate(open(listed, encoding="utf-8").read().split()[1].split(":")):
            if os.path.isdir(path):
                moved[path] = f"classes/{place:03d}"
                shutil.copytree(path, os.path.join(new, moved[path]))
                if "/build/" in path and path.endswith("/main"):
                    shutil.copytree(path, os.path.join(new, "main"), dirs_exist_ok=True)
            elif os.path.isfile(path):
                moved[path] = f"jars/{place:03d}-{os.path.basename(path)}"
                shutil.copy2(path, os.path.join(new, moved[path]))
        os.makedirs(compiler(home), exist_ok=True)
        compilers, needed = (part.split() for part in open(kotlinc, encoding="utf-8").read().split("\n\n"))
        running = {os.path.basename(path) for path in moved}
        for path in needed:  # what only the compiler wants: the game brings it from elsewhere
            if path.endswith(".jar") and os.path.basename(path) not in running:
                shutil.copy2(path, os.path.join(new, "compile"))
        for path in compilers:
            if not os.path.exists(os.path.join(compiler(home), os.path.basename(path))):
                shutil.copy2(path, compiler(home))
        text = open(config, encoding="utf-8").read()
        log4j = re.search(r"log4j.configurationFile=(\S+)", text)[1]
        shutil.copy2(log4j, os.path.join(new, "log4j.xml"))
        for path in sorted(moved, key=len, reverse=True):
            text = text.replace(path, os.path.join(home, moved[path]))
        write(os.path.join(new, "launch.cfg"), text.replace(log4j, os.path.join(home, "log4j.xml")))
        classpath = ":".join(os.path.join(home, path) for path in moved.values())
        write(os.path.join(new, "classpath"), classpath)
        write(os.path.join(new, "arguments"), "\n".join(f"-classpath\n{classpath}" if argument.startswith("@") else f"-Dfabric.dli.config={home}/launch.cfg" if argument.startswith("-Dfabric.dli.config=") else argument
                                                       for argument in arguments[1:]) + "\n--username\nBot\n")  # always the same skin
        write(os.path.join(new, "main/files.json"), json.dumps({path: hashed(data) for path, data in sources(None).items() if path.startswith("src/main/")}))
    shutil.copy2(os.path.join(ROOT, "tools/sim-video/draw.sh"), new)
    os.rename(new, home)
    subprocess.run(["bash", "-c", training(home)], check=False)


def training(home):
    """Script that leaves the game's classes ready to run beside the installation, for the Java of the machine it runs on: a walk begins ten
    seconds earlier. The order of the class path must stay."""
    command = shlex.join([*JAVA, "-XX:AOTCacheOutput=walk.aot", "-cp", ":".join(libraries(home)), "net.minecraft.server.Main", "--initSettings"])
    return f'folder="$(mktemp -d -p {home})"; cd "$folder"; {command} > /dev/null 2>&1; mv -f walk.aot ..; rm -rf "$folder"'


def java(home):
    return [*JAVA, f"-XX:AOTCache={home}/walk.aot"]


def compiler(home):
    """The folder of the Kotlin compiler: it outlives the installations, since its warm start takes minutes to make."""
    version = re.search(r"^kotlin_version=(\S+)", open(os.path.join(ROOT, "gradle.properties"), encoding="utf-8").read(), re.MULTILINE)[1]
    return os.path.join(os.path.dirname(os.path.dirname(home)), "kotlinc-" + version)


def write(path, text):
    with open(path, "w", encoding="utf-8") as handle:
        handle.write(text)


# The walker of a commit: only what differs from the nearest commit that is already there is compiled again.

MAIN = ("src/main/kotlin/", "src/main/java/")
BODY = [TRAVEL + "BlockBody.kt", TRAVEL + "BlockEffects.kt"]
NOT_NEEDED = ("Test.kt", "CrossScenes.kt")
KEPT_STATES = 12
ROUNDS, MANY = 4, 300


def hashed(data):
    return hashlib.sha256(data).hexdigest()[:16]


def sources(ref):
    """Path and content of every file the walks of a commit are made of (None: the working tree). The walks themselves always come from here."""
    if ref:
        packed = subprocess.run(["git", "-C", ROOT, "archive", ref, *MAIN, TRAVEL], check=True, capture_output=True).stdout
        with tarfile.open(fileobj=io.BytesIO(packed)) as archive:
            found = {member.name: archive.extractfile(member).read() for member in archive if member.isfile()}
    else:
        found = {}
        for top in (*MAIN, TRAVEL):
            for folder, _, names in os.walk(os.path.join(ROOT, top)):
                found.update({os.path.relpath(os.path.join(folder, name), ROOT): content(os.path.join(folder, name)) for name in names})
    found = {path: data for path, data in found.items() if path.startswith(MAIN) and path.endswith((".kt", ".java")) or path in BODY}
    tool = [TRAVEL + "cross/" + name for name in sorted(os.listdir(os.path.join(ROOT, TRAVEL, "cross"))) if name.endswith(".kt") and not name.endswith(NOT_NEEDED)]
    for path in tool + [TESTMOD + "TripList.kt", TESTMOD + "TripReference.kt"] + [path for path in BODY if path not in found]:
        found[path] = content(os.path.join(ROOT, path))
    return found


def walker(store, home, ref, say, whole=False):
    """The folder with the classes of a commit."""
    files = sources(ref)
    hashes = {path: hashed(data) for path, data in sorted(files.items())}
    key = digest(json.dumps(hashes), "whole" if whole else "")
    place = os.path.join(store, "states", key)
    if not os.path.exists(place):
        with locked(KOTLIN_LOCK, say, KOTLIN_MB):
            if not os.path.exists(place):
                Compiler(home, files, hashes, say).build(place, None if whole else nearest(store, home, hashes))
    os.utime(place)
    kept = sorted((entry.path for entry in os.scandir(os.path.join(store, "states")) if entry.is_dir() and not entry.name.endswith(".new")), key=os.path.getmtime)
    for old in kept[:-KEPT_STATES]:
        shutil.rmtree(old, ignore_errors=True)
    return place


def differing(hashes, other):
    return [path for path in {**hashes, **other} if hashes.get(path) != other.get(path)]


def nearest(store, home, hashes):
    os.makedirs(os.path.join(store, "states"), exist_ok=True)
    known = [os.path.join(home, "main")] + [entry.path for entry in os.scandir(os.path.join(store, "states")) if os.path.exists(os.path.join(entry.path, "files.json")) and not entry.name.endswith(".new")]
    return min(known, key=lambda place: len(differing(hashes, json.load(open(os.path.join(place, "files.json"), encoding="utf-8")))))


def libraries(home):
    return [path for path in open(os.path.join(home, "classpath"), encoding="utf-8").read().split(":") if path.endswith(".jar")]


class Compiler:
    def __init__(self, home, files, hashes, say):
        self.home, self.files, self.hashes, self.say = home, files, hashes, say
        self.libraries = [*libraries(home), *sorted(glob.glob(home + "/compile/*.jar"))]
        self.round = 0

    def build(self, place, base):
        self.new = place + ".new"
        shutil.rmtree(self.new, ignore_errors=True)
        for path, data in self.files.items():
            target = os.path.join(self.new, "sources", path)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with open(target, "wb") as handle:
                handle.write(data)
        self.classes = os.path.join(self.new, "classes")
        if base:
            subprocess.run(["cp", "-al", base if os.path.basename(base) == "main" else os.path.join(base, "classes"), self.classes], check=True)
            before = json.load(open(os.path.join(base, "files.json"), encoding="utf-8"))
            changed = differing(self.hashes, before)
            self.say(f"compiles {len(changed)} files that differ from the nearest commit already there")
            try:
                self.rounds(changed)
            except CompileError as error:
                self.say(f"not in pieces ({str(error).splitlines()[0][:200]}), compiles all of it: some minutes")
                base = None
        if not base:
            shutil.rmtree(self.classes, ignore_errors=True)
            os.makedirs(self.classes)
            self.compile(list(self.files))
        shutil.rmtree(os.path.join(self.new, "sources"))
        write(os.path.join(self.new, "files.json"), json.dumps(self.hashes))
        os.rename(self.new, place)

    def rounds(self, changed):
        """The changed files, then every file whose classes use something that is no longer there as it was, and so on."""
        done = set()
        while changed:
            if self.round == ROUNDS or len(done) + len(changed) > MANY:
                raise CompileError(f"{len(done) + len(changed)} files hang on it")
            done.update(changed)
            stale = [name for path in changed for name in self.made_from(path)]
            before = self.members(stale)
            for name in stale:
                os.remove(os.path.join(self.classes, name))
            present = [path for path in changed if path in self.files]
            self.compile(present)
            after = self.members([name for path in present for name in self.made_from(path)])
            lost, constants = {}, set()  # by class: the names that are gone, or None for all of it
            for owner, lines in before.items():
                now = after.get(owner, set())
                bodies = self.round == 1 and any(re.search(r"(?<!private )\binline fun\b", self.files[path].decode()) for path in present if os.path.basename(path).split(".")[0] in (owner.rsplit("/", 1)[-1].removesuffix("Kt"), owner.rsplit("/", 1)[-1].split("$")[0]))
                if bodies or any(" abstract " in line for line in now - lines) or not now:
                    lost[owner] = None
                    continue
                gone = lines - now
                if any("class " in line or "interface " in line for line in gone):
                    lost[owner] = None
                elif gone:
                    lost[owner] = {match[1] if (match := re.search(r"([\w$-]+)\(", line) or re.search(r"([\w$]+)(?: = .*)?;$", line)) else "" for line in gone}
                    if any(f"{owner.replace('/', '.')}(" in line for line in gone):
                        lost[owner].add("<init>")
                    constants |= {match[1] for line in gone if (match := re.search(r"(\w+) = .*;$", line))}
            changed = [path for path in self.users(lost, constants) if path in self.files and path not in done]

    def users(self, lost, constants):
        """The source files whose classes name what is lost. A constant leaves no trace in the class that uses it: there the source is searched."""
        found = set()
        marks = {owner: (re.compile(re.escape(owner.encode()) + rb"(?![\w$])"), None if names is None else [utf8(name) for name in names]) for owner, names in lost.items()}
        for folder, _, names in os.walk(self.classes) if lost else ():
            for name in names:
                if name.endswith(".class"):
                    data = content(os.path.join(folder, name))
                    if any(owner.search(data) and (members is None or any(member in data for member in members)) for owner, members in marks.values()):
                        if match := re.search(rb"\x01..((?:\w|-)+\.(?:kt|java))", data, re.DOTALL):
                            found.add(os.path.join(os.path.relpath(folder, self.classes), match[1].decode()))
        word = re.compile(r"\b(" + "|".join(constants) + r")\b") if constants else None
        return [path for path, data in self.files.items() if re.sub(r"^src/\w+/\w+/", "", path) in found or word and word.search(data.decode())]

    def made_from(self, path):
        """The class files of a source file, by the name they carry."""
        folder, name = os.path.split(re.sub(r"^src/\w+/\w+/", "", path))
        mark = utf8(name)
        home = os.path.join(self.classes, folder)
        return [os.path.join(folder, entry) for entry in (os.listdir(home) if os.path.isdir(home) else []) if entry.endswith(".class") and mark in content(os.path.join(home, entry))]

    def members(self, names):
        """What others can see of these classes, by class."""
        if not names:
            return {}
        text = subprocess.run(["javap", "-p", "-constants", *names], cwd=self.classes, capture_output=True, text=True, check=True).stdout
        found, owner = {}, None
        for line in text.splitlines():
            if line.startswith("  "):
                if " private " not in " " + line and line.strip() != "static {};":
                    found[owner].add(line.strip())
            elif match := re.search(r"(?:class|interface|enum|record) ([\w.$]+)", line):
                owner = match[1].replace(".", "/")
                found[owner] = {line.strip()}
        return found

    def compile(self, paths):
        self.round += 1
        out = os.path.join(self.new, f"out{self.round}")
        os.makedirs(out)
        there = [os.path.join(self.new, "sources", path) for path in paths]
        java = [path for path in there if path.endswith(".java")]
        classpath = ":".join([self.classes, *self.libraries])
        cache = os.path.join(compiler(self.home), "start.aot")  # the first compiler leaves its warm start for the others: a third less time
        if len(java) < len(there):
            listed = os.path.join(self.new, f"files{self.round}")
            write(listed, "\n".join(["-no-stdlib", "-no-reflect", "-jvm-target", "25", "-nowarn", f"-Xfriend-paths={self.classes}", "-module-name", "xclipsen-mod_main", "-cp", classpath, "-d", out, *there]))
            self.run(["java", "-Xmx1300m", "-XX:+UseSerialGC", f"-XX:{'AOTCache' if os.path.exists(cache) else 'AOTCacheOutput'}={cache}", "-Xlog:disable", "-Xlog:all=off",
                      "-cp", ":".join(sorted(glob.glob(compiler(self.home) + "/*.jar"))), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + listed])
        if java:
            self.run(["javac", "-nowarn", "-d", out, "-cp", ":".join([out, classpath]), *java])
        module = os.path.join(out, "META-INF/xclipsen-mod_main.kotlin_module")
        if os.path.exists(module):  # beside the one of the base: it only names what this round made
            os.rename(module, os.path.join(out, f"META-INF/{os.path.basename(self.new)}{self.round}.kotlin_module"))
        subprocess.run(["cp", "-al", "--remove-destination", out + "/.", self.classes], check=True)
        shutil.rmtree(out)

    def run(self, command):
        done = subprocess.run(command, capture_output=True, text=True)
        if done.returncode:
            errors = [line for line in (done.stdout + done.stderr).splitlines() if "error:" in line] or (done.stdout + done.stderr).splitlines()[-5:]
            raise CompileError("\n".join(line.replace(os.path.join(self.new, "sources") + "/", "") for line in errors[:20]))


class CompileError(Exception):
    pass
