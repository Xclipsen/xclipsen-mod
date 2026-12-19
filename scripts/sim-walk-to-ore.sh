#!/usr/bin/env bash
# Runs the Auto Miner itself with Walk to Ore in the Glacite Tunnels of the mining sim: the Commissions preset works the
# sim's Glacite Tunnels commissions (tab widget, progress, completion lines), walks to the next spot of the chosen
# commission's ore when none is in reach, and throws the kit drill's simulated Pickobulus (tab line, right click,
# cooldown and chat lines like Hypixel's). Prints scripts/sim-walk-to-ore-report.py after the usual mining report.
# See docs/commission-walker.md.
#
# Usage: scripts/sim-walk-to-ore.sh [seconds]      (run time, default 720)
#
# Environment (all optional; every XCLIPSEN_SIM_* variable of scripts/sim-autotest.sh works too):
#   XCLIPSEN_SIM_START_AT       start position (default -40.5,146,358.5: a Glacite-rich tunnel)
#   XCLIPSEN_SIM_TERRAIN        terrain for a fresh world (default data/glacite-region)
#   XCLIPSEN_SIM_SET            sim settings (default miningSpeed=2466,glaciteRegenDelay=3600,pickobulusAbility=true,
#                               pickobulusCooldown=36: la's Mining Speed and Pickobulus cooldown, the wiki's 3 min regen)
#   XCLIPSEN_SIM_MINER_CONFIG   Auto Miner fields (default autoMinerPreset=commissions,autoMinerWalkToOre=true)
#   XCLIPSEN_SIM_COMMISSIONS    commission set (default glacite)
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
seconds="${1:-720}"
label="${XCLIPSEN_SIM_LABEL:-walk-to-ore-$(date +%s)}"
if ! [[ "$label" =~ ^[A-Za-z0-9._-]+$ ]]; then
	echo "XCLIPSEN_SIM_LABEL may only contain letters, digits, '.', '_' and '-'." >&2
	exit 2
fi

status=0
XCLIPSEN_SIM_SCENARIO=mining \
	XCLIPSEN_SIM_MINER=macro \
	XCLIPSEN_SIM_LABEL="$label" \
	XCLIPSEN_SIM_COMMISSIONS="${XCLIPSEN_SIM_COMMISSIONS:-glacite}" \
	XCLIPSEN_SIM_TERRAIN="${XCLIPSEN_SIM_TERRAIN:-$root/data/glacite-region}" \
	XCLIPSEN_SIM_SET="${XCLIPSEN_SIM_SET:-miningSpeed=2466,glaciteRegenDelay=3600,pickobulusAbility=true,pickobulusCooldown=36}" \
	XCLIPSEN_SIM_MINER_CONFIG="${XCLIPSEN_SIM_MINER_CONFIG:-autoMinerPreset=commissions,autoMinerWalkToOre=true}" \
	XCLIPSEN_SIM_START_AT="${XCLIPSEN_SIM_START_AT--40.5,146,358.5}" \
	"$root/scripts/sim-autotest.sh" "$seconds" || status=$?

log="$root/build/sim-autotest/$label/client.log"
if [[ -f "$log" ]]; then
	python3 -I "$root/scripts/sim-walk-to-ore-report.py" "$log" | tee "$root/build/sim-autotest/$label/walk-to-ore-report.txt"
fi
exit "$status"
