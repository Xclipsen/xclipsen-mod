#!/usr/bin/env bash
# Whole crossings of all stored islands, walked offline by the mod's own walker, many at once, and judged for everything that
# does not look like a player (docs/testing.md, "Crossings without the game"). Uploads nothing, starts no client.
#
#   scripts/cross-walks.sh                                   all islands and players, 60 drawn ways an island on top
#   scripts/cross-walks.sh hub,crimson                       two islands
#   scripts/cross-walks.sh hub 40,60,r3 p1,p1w              trips (r3: the third drawn one) and players (p1 la, p1b, p2, p4 to p8 as in the simulation; w = with warps)
#   scripts/cross-walks.sh trace hub 40a p1                  every tick of one walk
#   scripts/cross-walks.sh trace hub "57,75,101;38,122,96" p1jw      the same for a way of your own: feet cells, two or more
#   scripts/cross-walks.sh replay crimson <client.log>       the keys a client logged (sim-travel.sh), pressed on the body here: does it move like the game's?
#   XCLIPSEN_CROSS_COMPARE="before=<folder>,..." scripts/cross-walks.sh     the report with earlier results beside it
#
# Environment: XCLIPSEN_CROSS_LISTS (default scripts/cross-walks), XCLIPSEN_CROSS_OUT (build/cross-walks/out),
# XCLIPSEN_CROSS_THREADS (half the cores), XCLIPSEN_CROSS_RANDOM (60), XCLIPSEN_CROSS_SEEDS (1), XCLIPSEN_CROSS_XMX (3g),
# XCLIPSEN_CROSS_REACH (blocks from a goal that count as there; 0: only its own cell), XCLIPSEN_CROSS_HISTORY (a table that gets one line more per run).
set -euo pipefail
cd "$(dirname "$0")/.."
trace=0
if [[ "${1:-}" == trace ]]; then trace=1; shift; fi
replay=""
if [[ "${1:-}" == replay ]]; then replay="$(realpath "${3:?usage: scripts/cross-walks.sh replay <island> <client.log>}")"; set -- "$2"; fi
islands="${1:-}" trips="${2:-}" profiles="${3:-p1,p1w,p2,p4,p5,p6,p7}"
[[ "$trace" == 0 || ( -n "$islands" && -n "$trips" ) ]] || { echo "usage: scripts/cross-walks.sh trace <island> <trip> [player]" >&2; exit 2; }
[[ "$trace" == 0 || $# -ge 3 ]] || profiles=p1
[[ "$trips" != *';'* || "$trace" == 1 ]] || { echo "a way of your own is only shown: scripts/cross-walks.sh trace $islands \"$trips\"" >&2; exit 2; }
main="$(cd "$(git rev-parse --path-format=absolute --git-common-dir)/.." && pwd)"
data="$PWD/data"; [[ -d "$data/islands" ]] || data="$main/data"
lists="$(realpath -m "${XCLIPSEN_CROSS_LISTS:-scripts/cross-walks}")"
pads="$PWD/scripts/cross-walks/pads.csv"
[[ -d "$data/islands" && -d "$lists" ]] || { echo "no island maps ($data/islands) or no lists ($lists)" >&2; exit 2; }
work="$PWD/build/cross-walks"; out="${XCLIPSEN_CROSS_OUT:-$work/out}"
# The flat maps and the best ways on foot only change with the maps: one copy for every worktree.
store="$data/cross-walks"; mkdir -p "$work" "$store"

# Compiles main, testmod and tests and asks Gradle for their classpath; under the build lock, without the upload.
cat > "$work/classpath.gradle" <<'GRADLE'
allprojects { afterEvaluate { project ->
	if (project == project.rootProject) project.tasks.register("printCrossClasspath") {
		dependsOn("testClasses")
		def files = project.sourceSets.test.runtimeClasspath
		def target = new File(System.getProperty("crossClasspath"))
		doLast { target.text = files.files.collect { it.absolutePath }.join(File.pathSeparator) }
	}
} }
GRADLE
lock="${XCLIPSEN_GRADLE_LOCK:-/tmp/xclipsen-gradle.lock}"
flock -w 7200 "$lock" ./gradlew -q -I "$work/classpath.gradle" -DcrossClasspath="$work/classpath" printCrossClasspath -PskipUpload

arguments=(maps="$data/islands" terrain="$store" lists="$lists" pads="$pads" out="$out" profiles="$profiles" threads="${XCLIPSEN_CROSS_THREADS:-$(( ($(nproc) + 1) / 2 ))}" seeds="${XCLIPSEN_CROSS_SEEDS:-1}")
[[ -z "$islands" ]] || arguments+=(islands="$islands")
if [[ "$trips" == *';'* ]]; then arguments+=(places="$trips"); elif [[ -n "$trips" ]]; then arguments+=(trips="$trips"); fi
arguments+=(random="${XCLIPSEN_CROSS_RANDOM:-60}")
[[ -z "${XCLIPSEN_CROSS_REACH:-}" ]] || arguments+=(reach="$XCLIPSEN_CROSS_REACH")
[[ "$trace" == 0 ]] || arguments+=(trace=1 threads=1)
[[ -z "$replay" ]] || arguments+=(replay="$replay")
nice -n 10 java "-Xmx${XCLIPSEN_CROSS_XMX:-3g}" --sun-misc-unsafe-memory-access=allow -cp "$(cat "$work/classpath")" \
	de.xclipsen.ircbridge.automation.travel.cross.CrossMain "${arguments[@]}" 2>&1 | grep --line-buffered -v '^WARNING'
[[ "$trace" == 0 && -z "$replay" ]] || exit 0

now="$(git rev-parse --short HEAD)"; [[ -z "$(git status --porcelain --untracked-files=no)" ]] || now="$now+"
states=(); IFS=',' read -r -a states <<< "${XCLIPSEN_CROSS_COMPARE:-}"
history=(); [[ -z "${XCLIPSEN_CROSS_HISTORY:-}" ]] || history=(--history "$XCLIPSEN_CROSS_HISTORY")
python3 -I scripts/cross-walks-report.py "${history[@]}" "${states[@]}" "$now=$out" | tee "$out/report.md"
