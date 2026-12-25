#!/usr/bin/env bash
# Runs the commission walker (autominer/walk, phase 1) in the Glacite Tunnels of the mining sim: the walker finds the
# next spot of the goal ore family and walks there, the scripted miner mines only that family at each spot, and a
# simulated Pickobulus is thrown by the chosen policy (src/testmod/.../WalkerSim.kt). Prints the walker report
# (scripts/sim-walker-report.py) after the usual mining report. See docs/commission-walker.md.
#
# Usage: scripts/sim-walker.sh [seconds]      (run time, default 600)
#
# Environment (all optional; every XCLIPSEN_SIM_* variable of scripts/sim-autotest.sh works too):
#   XCLIPSEN_WALK_FAMILIES    goal families, comma-separated: glacite, umber, tungsten, aquamarine, citrine, peridot, onyx
#                             (default glacite)
#   XCLIPSEN_WALK_PICKOBULUS  rule (default: PickobulusPolicy), always (throw as soon as ready on a goal block) or off
#   XCLIPSEN_WALK_COOLDOWN    Pickobulus cooldown in ticks (default 720: la's measured 36 s)
#   XCLIPSEN_WALK_MIN_SHARE, XCLIPSEN_WALK_MIN_TICKS, XCLIPSEN_WALK_MAX_HOLD, XCLIPSEN_WALK_FLOOR
#                             PickobulusPolicy.Options for this run (default: the policy's defaults)
#   XCLIPSEN_WALK_TRIPS       fixed trips instead of mining: x,y,z>x,y,z[;...] feet cells, or 1 for the standard set below. The
#                             walker travels each one with the kit's AOTV (WalkerTrips.kt); the report compares trip ticks,
#                             standing before clicks, chained clicks, warp outcomes and falls (scripts/sim-walker-trips-report.py)
#   XCLIPSEN_WALK_GEAR        trips: all (default), transmission (no etherwarps) or none (on foot)
#   XCLIPSEN_SIM_START_AT     start position (default -40.5,146,358.5: a Glacite-rich tunnel)
#   XCLIPSEN_SIM_TERRAIN      terrain for a fresh world (default data/glacite-region: the merged Glacite Tunnels regions,
#                             docs/commission-walker.md)
#   XCLIPSEN_SIM_SET          sim settings (default miningSpeed=2466,glaciteRegenDelay=3600: la's Mining Speed and the
#                             wiki's 3 min Glacite and gemstone regeneration)
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
run_dir="$root/build/sim-autotest/run"
config="$run_dir/walker-sim.properties"
seconds="${1:-600}"
label="${XCLIPSEN_SIM_LABEL:-walker-$(date +%s)}"
if ! [[ "$label" =~ ^[A-Za-z0-9._-]+$ ]]; then
	echo "XCLIPSEN_SIM_LABEL may only contain letters, digits, '.', '_' and '-'." >&2
	exit 2
fi
number='^[0-9]+([.][0-9]+)?$'
for name in XCLIPSEN_WALK_COOLDOWN XCLIPSEN_WALK_MIN_SHARE XCLIPSEN_WALK_MIN_TICKS XCLIPSEN_WALK_MAX_HOLD XCLIPSEN_WALK_FLOOR; do
	value="${!name:-}"
	if [[ -n "$value" && ! "$value" =~ $number ]]; then
		echo "$name must be a number, got '$value'." >&2
		exit 2
	fi
done
families="${XCLIPSEN_WALK_FAMILIES:-glacite}"
if ! [[ "$families" =~ ^[a-z,]+$ ]]; then
	echo "XCLIPSEN_WALK_FAMILIES must be a comma-separated list of family names, got '$families'." >&2
	exit 2
fi
pickobulus="${XCLIPSEN_WALK_PICKOBULUS:-rule}"
trips="${XCLIPSEN_WALK_TRIPS:-}"
if [[ "$trips" == 1 ]]; then
	# Between listed spots (glacite-spots.json) all over the tunnels: 25 to 160 blocks, level, up and down, corners and ice.
	trips="-41,146,358>-88,151,337;-10,121,208>-53,123,289;108,122,309>80,118,300;25,124,362>25,120,269;-39,125,290>-10,121,208"
	trips+=";80,118,300>-10,121,208;52,134,329>84,151,348;-53,123,289>-10,121,208;25,120,269>25,124,362;80,118,300>25,124,362"
	trips+=";25,124,362>-88,151,337;-39,125,290>108,122,309;84,151,348>108,122,309;-10,121,208>25,120,269"
fi
if [[ -n "$trips" && ! "$trips" =~ ^[-0-9,\;\>]+$ ]]; then
	echo "XCLIPSEN_WALK_TRIPS must be x,y,z>x,y,z[;...] or 1, got '$trips'." >&2
	exit 2
fi
gear="${XCLIPSEN_WALK_GEAR:-all}"
case "$gear" in all | transmission | none) ;; *) echo "XCLIPSEN_WALK_GEAR must be all, transmission or none." >&2; exit 2 ;; esac
default_set="miningSpeed=2466,glaciteRegenDelay=3600"
[[ -n "$trips" ]] && default_set+=",infiniteMana=true,speed=350"
case "$pickobulus" in rule | always | off) ;; *) echo "XCLIPSEN_WALK_PICKOBULUS must be rule, always or off." >&2; exit 2 ;; esac

mkdir -p "$run_dir"
cleanup() { rm -f -- "$config"; }
trap cleanup EXIT
{
	echo "families=$families"
	echo "pickobulus=$pickobulus"
	[[ -n "${XCLIPSEN_WALK_COOLDOWN:-}" ]] && echo "cooldown=$XCLIPSEN_WALK_COOLDOWN"
	[[ -n "${XCLIPSEN_WALK_MIN_SHARE:-}" ]] && echo "minShare=$XCLIPSEN_WALK_MIN_SHARE"
	[[ -n "${XCLIPSEN_WALK_MIN_TICKS:-}" ]] && echo "minTicks=$XCLIPSEN_WALK_MIN_TICKS"
	[[ -n "${XCLIPSEN_WALK_MAX_HOLD:-}" ]] && echo "maxHold=$XCLIPSEN_WALK_MAX_HOLD"
	[[ -n "${XCLIPSEN_WALK_FLOOR:-}" ]] && echo "floor=$XCLIPSEN_WALK_FLOOR"
	[[ -n "$trips" ]] && printf 'trips=%s\ngear=%s\n' "$trips" "$gear"
	true
} > "$config"

status=0
XCLIPSEN_SIM_SCENARIO=mining \
	XCLIPSEN_SIM_MINER=none \
	XCLIPSEN_SIM_LABEL="$label" \
	XCLIPSEN_SIM_TERRAIN="${XCLIPSEN_SIM_TERRAIN:-$root/data/glacite-region}" \
	XCLIPSEN_SIM_SET="${XCLIPSEN_SIM_SET:-$default_set}" \
	XCLIPSEN_SIM_START_AT="${XCLIPSEN_SIM_START_AT--40.5,146,358.5}" \
	"$root/scripts/sim-autotest.sh" "$seconds" || status=$?

log="$root/build/sim-autotest/$label/client.log"
if [[ -f "$log" && -n "$trips" ]]; then
	python3 -I "$root/scripts/sim-walker-trips-report.py" "$log" | tee "$root/build/sim-autotest/$label/trips-report.txt"
elif [[ -f "$log" ]]; then
	python3 -I "$root/scripts/sim-walker-report.py" "$log" | tee "$root/build/sim-autotest/$label/walker-report.txt"
fi
exit "$status"
