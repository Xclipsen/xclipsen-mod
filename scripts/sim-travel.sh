#!/usr/bin/env bash
# Runs the fixed trips of the lists in src/testmod/resources/xclipsen_testmod_trips (one per island, README.md there) with the
# mod's walker in the simulation, one client start per island, and prints the pass numbers (scripts/sim-travel-report.py).
# See docs/testing.md.
#
# Usage: scripts/sim-travel.sh [islands] [trips]
#   islands   names of the lists there, comma-separated (default: every list)
#   trips     numbers of the list, comma-separated; 4 means 4a and 4b (default: all of the island)
#
# Environment (all optional; the client settings of scripts/sim-autotest.sh work too):
#   XCLIPSEN_TRIP_PROFILE   P1 (default), P1b, P2 to P12, or P0 (as the trips ran before the profiles): docs/testing.md;
#                           several, comma-separated, run one after the other in the same client
#   XCLIPSEN_TRIP_SEED      seed of the disturbances (default 1)
#   XCLIPSEN_TRIP_REPEATS   how often every trip runs (default 1)
#   XCLIPSEN_TRIP_SET       more sim settings for every trip, key=value[,key=value...]
#   XCLIPSEN_TRIP_SECONDS   longest run per island in real seconds (default 840; the client closes after the last trip)
#   XCLIPSEN_TRIP_REALTIME  1 = 20 ticks per second on the wall clock instead of as fast as the machine can (docs/testing.md)
#   XCLIPSEN_TRIP_JOBS      islands at the same time, each with its own client (default 1, 2 where XCLIPSEN_SECOND_LOCK is set)
#   XCLIPSEN_TRIP_LABEL     name of the run (default travel-<profile>-<time>): the logs go to build/sim-autotest/<label>-<island>
#   XCLIPSEN_TRIP_DIR       a folder with more lists, before those of the repo
#   XCLIPSEN_TRIP_COURSE    quick or full: instead of the trips `/xclipsen dev path course [full]` from the start of each, and
#                           its lines instead of the pass numbers; goto: `/xclipsen dev path goto` to the goal of each; stop:
#                           a course (or at a fishing stand `goto`) ended by command, key and chat (docs/testing.md)
#   XCLIPSEN_TRIP_COMPARE   log(s) of an earlier run to show beside this one, comma-separated
#
# Every island needs its cached terrain in data/islands/<island> or data/<island>-region (docs/testing.md).
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ -n "${1:-}" ]]; then
	IFS=',' read -r -a islands <<< "$1"
else
	islands=()
	for list in "$root"/src/testmod/resources/xclipsen_testmod_trips/*.txt; do
		islands+=("$(basename "$list" .txt)")
	done
fi
[[ -n "${XCLIPSEN_TRIP_DIR:-}" ]] && XCLIPSEN_TRIP_DIR="$(realpath "$XCLIPSEN_TRIP_DIR")"
export XCLIPSEN_TRIP_TRIPS="${2:-}"
export XCLIPSEN_TRIP_PROFILE="${XCLIPSEN_TRIP_PROFILE:-P1}"
default_label="travel-${XCLIPSEN_TRIP_PROFILE,,}-$(date +%s)"
label="${XCLIPSEN_TRIP_LABEL:-${default_label//,/-}}"
if ! [[ "$XCLIPSEN_TRIP_TRIPS" =~ ^[0-9a-z,]*$ ]]; then
	echo "Trips are numbers of the list like 4 or 4a, comma-separated, got '$XCLIPSEN_TRIP_TRIPS'." >&2
	exit 2
fi
profile='[Pp]([0-9]|1[0-2]|1[Bb])'
if ! [[ "$XCLIPSEN_TRIP_PROFILE" =~ ^$profile(,$profile)*$ ]]; then
	echo "XCLIPSEN_TRIP_PROFILE must be P0 to P12 or P1b, or several of them comma-separated, got '$XCLIPSEN_TRIP_PROFILE'." >&2
	exit 2
fi
if ! [[ "${XCLIPSEN_TRIP_COURSE:-}" =~ ^(quick|full|goto|stop)?$ ]]; then
	echo "XCLIPSEN_TRIP_COURSE must be quick, full, goto or stop, got '$XCLIPSEN_TRIP_COURSE'." >&2
	exit 2
fi
if ! [[ "$label" =~ ^[A-Za-z0-9._-]+$ ]]; then
	echo "XCLIPSEN_TRIP_LABEL may only contain letters, digits, '.', '_' and '-'." >&2
	exit 2
fi

run_island() {
	# The killed client ends with an error now and then; the report says which trips are missing.
	XCLIPSEN_SIM_SCENARIO=travel XCLIPSEN_SIM_ISLAND="$1" XCLIPSEN_SIM_LABEL="$label-$1" \
		"$root/scripts/sim-autotest.sh" "${XCLIPSEN_TRIP_SECONDS:-840}" || echo "The $1 run ended with an error." >&2
}
jobs="${XCLIPSEN_TRIP_JOBS:-$([[ -n "${XCLIPSEN_SECOND_LOCK:-}" ]] && echo 2 || echo 1)}"
for island in "${islands[@]}"; do
	while (( $(jobs -rp | wc -l) >= jobs )); do wait -n || true; done
	if (( jobs > 1 )); then run_island "$island" 2>&1 | sed -u "s/^/$island: /" & else run_island "$island"; fi
done
wait
logs=()
for island in "${islands[@]}"; do
	log="$root/build/sim-autotest/$label-$island/client.log"
	[[ -f "$log" ]] && logs+=("$log")
done
if (( ${#logs[@]} == 0 )); then
	echo "No log to report on." >&2
	exit 1
fi
if [[ -n "${XCLIPSEN_TRIP_COURSE:-}" ]]; then
	grep -ahoE '\[Trips\] COURSE .*|\[PTDBG t=[0-9]+\] COURSE .*|\[Path\] .*' "${logs[@]}" | tee "$root/build/sim-autotest/$label-report.txt"
	exit
fi
compare=()
[[ -n "${XCLIPSEN_TRIP_COMPARE:-}" ]] && compare=(--compare "$XCLIPSEN_TRIP_COMPARE")
python3 -I "$root/scripts/sim-travel-report.py" "${compare[@]}" "${logs[@]}" | tee "$root/build/sim-autotest/$label-report.txt"
