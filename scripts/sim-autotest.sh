#!/usr/bin/env bash
# Runs the Hideonleaf bot (or, with XCLIPSEN_SIM_SCENARIO=mining, a miner in the Dwarven Mines, with divan the Divan Treasure
# Macro in the Crystal Hollows, with mobs a bot that kills mobs, with fairysouls Auto Fairy Souls on an island, or with travel the fixed
# trips of an island: start those with scripts/sim-travel.sh) unattended in the testmod's fake Hypixel (`runTestmodAuto`)
# on a virtual X display (Xvfb, Mesa software rendering) and prints its run statistics. See docs/hideonleaf-planner.md
# and, for mining and travel, docs/testing.md. Gradle always runs with -PskipUpload: a sim run never uploads a build into
# the privat release channel.
#
# Usage: scripts/sim-autotest.sh [seconds]      (bot run time, default 300)
#
# Environment (all optional):
#   XCLIPSEN_SIM_SCENARIO       hideonleaf (default) or mining: the Dwarven Mines world (dwarven_test) with Hypixel-style
#                               server-side mining; the report shows blocks, blocks/min, powder, break and regen times;
#                               travel: the trips of XCLIPSEN_SIM_ISLAND; divan: a Metal Detector game with 12 treasures and the
#                               four Keepers, over when the macro stops (give it 900 seconds); mobs: a bot that kills the mobs of
#                               XCLIPSEN_SIM_ISLAND, with a report of kills, damage, falls and stops; fairysouls: the bot collects the
#                               Fairy Souls of XCLIPSEN_SIM_ISLAND, with a report of finds, times, warps, stalls and double visits. Ends
#                               with exit code 1 when a soul the mod knew to be found was clicked again, or without a bot
#   XCLIPSEN_SIM_ISLAND         travel: the island, a trip list of src/testmod/resources/xclipsen_testmod_trips; mobs: hub or rift;
#                               fairysouls: an island with souls and a trip list (default spiders_den)
#   XCLIPSEN_SIM_MOBS           mobs: only these kinds, e.g. thrall,splatter (default: all of the island but the shy; crypt_ghoul,
#                               golden_ghoul, thrall, fledgling, splatter, shy)
#   XCLIPSEN_SIM_BOT            mobs: scripted = the simplest fighter there is instead of the mod's Mob Killing; fairysouls: check = no
#                               bot, but the menus, the tab list and three clicks, and whether the mod's own tracker reads them rightly
#   XCLIPSEN_SIM_ISLANDS        fairysouls: further islands of the run, name[,name...], each in a dimension of its own: the bot takes them all
#                               in a row, with /warp and the portals between them. Their terrain lies beside the one of XCLIPSEN_SIM_ISLAND
#   XCLIPSEN_SIM_WARPS_LOCKED   fairysouls: /warp destinations the account has no scroll for, id[,id...]
#   XCLIPSEN_SIM_SOULS_FOUND    fairysouls: ids of the souls found before the start, id+id, with ? at the end for one the mod does not
#                               know of (default: drawn, sim settings soulsFound and soulsUnknown)
#   XCLIPSEN_SIM_HEAL_WARPS     mobs: 1 = Mob Killing's Warp With Heal Mana on
#   XCLIPSEN_SIM_WEAPON         mobs: hyperion = a Hyperion with the Wither Impact in the hub instead of the sword
#   XCLIPSEN_SIM_SLAYER         mobs: 4 or 5 = Revenant Horror quests of this tier in the hub, and a Reaper Falchion
#   XCLIPSEN_SIM_SPEED          mobs: the player's Speed (default: 400 in the hub, 100 in the rift)
#   XCLIPSEN_SIM_MINER          mining: auto (default: the Auto Miner via /xclipsen miner start when that command
#                               exists, else the scripted miner), macro, commission (the Commission Macro),
#                               route (the Route Miner), scripted or none
#   XCLIPSEN_SIM_MINER_CONFIG   mining: miner settings for this run (not saved), autoMiner<Field>=value,
#                               commissionMacro<Field>=value or routeMiner<Field>=value[,...]; lists with +
#                               (e.g. autoMinerMode=fastest,autoMinerMineshaftHunting=true or routeMinerOres=umber+ruby);
#                               fairysouls: the same for autoFairySouls<Field>=value
#   XCLIPSEN_SIM_SET            mining, divan, mobs, fairysouls: sim settings for the run, key=value[,key=value...] (e.g. miningSpeed=3000,pingless=true)
#   XCLIPSEN_SIM_SEED           divan: where the treasures lie; mobs: where they stroll and hearts fall; fairysouls: which souls are
#                               found before the start (default 1)
#   XCLIPSEN_SIM_GOURMAND_AT    mining: start the Mithril Gourmand this many seconds into the run
#   XCLIPSEN_SIM_PORTAL_AT      mining: send the mineshaft portal line this many seconds into the run
#   XCLIPSEN_SIM_INVENTORY_AT   mining: open the inventory this many seconds into the run (the miner has to stop)
#   XCLIPSEN_SIM_COMMISSIONS    mining: 1 = show the sim's fake commissions (tab widget, progress, completion line) before
#                               the start, for the Commission Macro (XCLIPSEN_SIM_MINER=commission); glacite = the
#                               Glacite Tunnels set (Glacite/Umber/Tungsten/Onyx collectors); peridot = Peridot only, for
#                               the walker's far trips to the listed spots
#   XCLIPSEN_SIM_WALK           mining: walk while the miner runs, repeated: <keys>:<ticks>[,...] with keys forward, back,
#                               left, right, jump, sneak, sprint joined by '+', or stop (e.g. forward:20,stop:40,left+sneak:15)
#   XCLIPSEN_SIM_DUMMY          mining: x,y,z[;x,y,z...] feet positions of a dummy player only the client sees, moved to the
#                               next one every 15 s
#   XCLIPSEN_SIM_MINED          mining: x,y,z[;x,y,z...] spots (feet) other players emptied: the ore around them is bedrock
#   XCLIPSEN_SIM_LABEL          name of the run; output in build/sim-autotest/<label>/ (default: sim-<unix time>)
#   XCLIPSEN_SIM_LATENCY        input latency in ticks; AutoTest adds a jitter of 0-1 (default 3: the Hypixel round trip;
#                               fairysouls: 1, la's body p1)
#   XCLIPSEN_SIM_VARIATION      macro route/target variation 0..1 (default: the macro default)
#   XCLIPSEN_SIM_TERRAIN        Bobby world folder with the Galatea regions for a fresh world (default: data/galatea-region
#                               when it exists, else the testmod default on lab); mining: the merged Dwarven Mines regions
#                               (default: data/dwarven-region, see docs/testing.md)
#   XCLIPSEN_SIM_FRESH_WORLD    1 = build the test world from the terrain again (default: reuse the saved template)
#   XCLIPSEN_SIM_DUMP_TERRAIN   write the planner terrain dump (TerrainDump) to this file before the bot starts
#   XCLIPSEN_SIM_START_AT       x,y,z: put the player there on a platform that goes as the bot starts (e.g. above a shaft);
#                               mining: on the ground, no platform (default -55.5,143,137.5, a Mithril-rich spot; empty = landing);
#                               divan: likewise (default 668.5,65,301.5, outside the Mines of Divan but in sight of the scanner);
#                               mobs: likewise (default: the way down to the crypts, or the middle of the Rift's village);
#                               fairysouls: likewise (default: the island's spawn)
#   XCLIPSEN_SIM_FOLLOW         Follow Bullet for this run: true or false (default: the macro default, false)
#   XCLIPSEN_SIM_CLICK_DISTANCE Click Distance in blocks for this run (default: the macro default, 2.0)
#   XCLIPSEN_SIM_SETTINGS       sim settings file ({"version":1,"settings":{...}}, see SimSettings) for this run;
#                               needs the saved template world (not with XCLIPSEN_SIM_FRESH_WORLD=1)
#   XCLIPSEN_SIM_RENDER         1 = draw the world and take the screenshots (3 to 13 fps with software rendering). Default: no
#                               world picture and no screenshots, for 60 fps and more; ticks, camera and crosshair are the same
#   XCLIPSEN_SIM_JFR            1 = record a JFR profile of the client to <output>/client.jfr
#   XCLIPSEN_CLIENT_XMX         client heap (default 2G, travel 1200m, mobs 1536m)
#   XCLIPSEN_WINDOW_SIZE        WIDTHxHEIGHT (default 854x480)
#   XCLIPSEN_GRAPHICS_BACKEND   OPENGL or VULKAN (default OPENGL)
#   XCLIPSEN_TIMEOUT            seconds before the run is aborted (default: run time + 420)
#   XCLIPSEN_SECOND_LOCK        flock file of the machine's second heavy job, on a machine that has room for two: a travel run
#                               may take that one instead when two clients leave 4 GB (XCLIPSEN_CLIENT_MB each, default 2600)
#   XCLIPSEN_GRADLE_LOCK        flock file shared by every Gradle run on this machine (default: $TMPDIR/xclipsen-gradle.lock);
#                               never wrap this script in flock on it yourself
#   XCLIPSEN_LOCK_WAIT          seconds to wait for that lock (default: 7200)
#   XCLIPSEN_MIN_AVAILABLE_MB   abort below this much available RAM, checked after the lock (default: 3584)
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
lock="${XCLIPSEN_GRADLE_LOCK:-${TMPDIR:-/tmp}/xclipsen-gradle.lock}"
second_lock="${XCLIPSEN_SECOND_LOCK:-}"
# The other scenarios prepare build/sim-autotest/run themselves, which is slot 1.
[[ "${XCLIPSEN_SIM_SCENARIO:-}" == travel ]] || second_lock=""

available_mb() { awk '/^MemAvailable:/ { print int($2 / 1024) }' /proc/meminfo; }
# Whether two clients at full size still leave 4 GB; what the first one has already taken counts as theirs.
room_for_two() {
	local running
	running="$(ps -C java -o rss=,args= | awk '/fabric.dli.env=client/ { kb += $1 } END { print int(kb / 1024) }')"
	(( $(available_mb) + running >= 2 * ${XCLIPSEN_CLIENT_MB:-2600} + 4096 ))
}

# The client is as heavy as a build, so they must not overlap: the global Gradle lock, held by this script and the client until
# both are gone. Where the machine has room for two heavy jobs, the lock of the other one will do as well: in line for both.
echo "Waiting for the Gradle lock $lock${second_lock:+ or $second_lock} ..."
slot=1
exec 8>> "$lock"
flock -w "${XCLIPSEN_LOCK_WAIT:-7200}" 8 &
first=$!
second=""
trap 'kill $first $second 2>/dev/null || true' EXIT
if [[ -n "$second_lock" ]]; then
	exec 9>> "$second_lock"
	while kill -0 "$first" 2>/dev/null; do
		flock 9 &
		second=$!
		wait -n "$first" "$second" || true
		if kill -0 "$first" 2>/dev/null && room_for_two; then slot=2; break; fi
		kill "$second" 2>/dev/null || true
		wait "$second" || true
		flock -u 9
		kill -0 "$first" 2>/dev/null && sleep 10
	done
fi
if (( slot == 2 )); then
	kill "$first" 2>/dev/null || true
	wait "$first" || true
	exec 8>&-
elif ! wait "$first"; then
	echo "No free lock." >&2
	exit 1
fi
trap - EXIT

min_available_mb="${XCLIPSEN_MIN_AVAILABLE_MB:-3584}"
available_mb="$(available_mb)"
if (( available_mb < min_available_mb )); then
	echo "Only ${available_mb} MB RAM available, need ${min_available_mb} MB. Aborting." >&2
	exit 3
fi

scenario="${XCLIPSEN_SIM_SCENARIO:-hideonleaf}"
[[ "$scenario" != divan ]] || XCLIPSEN_SIM_ISLAND=crystal_hollows
[[ "$scenario" != fairysouls ]] || XCLIPSEN_SIM_ISLAND="${XCLIPSEN_SIM_ISLAND:-spiders_den}"
case "$scenario" in
	hideonleaf) level_id=galatea_test; template_name=world-template; default_terrain="$root/data/galatea-region" ;;
	mining) level_id=dwarven_test; template_name=world-template-dwarven; default_terrain="$root/data/dwarven-region" ;;
	travel | divan | mobs | fairysouls)
		island="${XCLIPSEN_SIM_ISLAND:-}"
		if ! [[ "$island" =~ ^[a-z0-9_]{1,32}$ ]]; then
			echo "XCLIPSEN_SIM_ISLAND must be the name of a trip list, got '$island'." >&2
			exit 2
		fi
		trip_list="$root/src/testmod/resources/xclipsen_testmod_trips/$island.txt"
		if [[ ! -f "$trip_list" && ! -f "${XCLIPSEN_TRIP_DIR:-}/$island.txt" ]]; then
			echo "There is no trip list $trip_list (README.md there says how to write one)." >&2
			exit 2
		fi
		[[ "$scenario" == fairysouls ]] || XCLIPSEN_SIM_ISLANDS=
		XCLIPSEN_SIM_ISLANDS="${XCLIPSEN_SIM_ISLANDS:-}"
		for more in ${XCLIPSEN_SIM_ISLANDS//,/ }; do
			if ! [[ "$more" =~ ^[a-z0-9_]{1,32}$ && -f "${trip_list%/*}/$more.txt" && -d "${XCLIPSEN_SIM_TERRAIN:-$root/data/islands/$island}/../$more" ]]; then
				echo "XCLIPSEN_SIM_ISLANDS: no trip list or no terrain for '$more'." >&2
				exit 2
			fi
		done
		if [[ "$scenario" == mobs && "$island" != hub && "$island" != rift ]]; then
			echo "The mobs live on hub and rift, not on '$island'." >&2
			exit 2
		fi
		# Built from the terrain every time, so a new terrain counts at once.
		XCLIPSEN_SIM_FRESH_WORLD=1
		level_id="travel_$island"
		template_name=world-template-travel # never saved
		default_terrain="$root/data/islands/$island"
		[[ -d "$default_terrain" ]] || default_terrain="$root/data/$island-region"
		;;
	*) echo "XCLIPSEN_SIM_SCENARIO must be hideonleaf, mining, divan, mobs, fairysouls or travel, got '$scenario'." >&2; exit 2 ;;
esac

# In the terrain of an island ("travel_<island>").
travels=0
[[ "$scenario" != travel && "$scenario" != divan && "$scenario" != mobs && "$scenario" != fairysouls ]] || travels=1

seconds="${1:-300}"
if ! [[ "$seconds" =~ ^[0-9]+$ ]] || (( seconds < 10 || seconds > 1800 )); then
	echo "Run time must be 10..1800 seconds, got '$seconds'." >&2
	exit 2
fi
label="${XCLIPSEN_SIM_LABEL:-sim-$(date +%s)}"
if ! [[ "$label" =~ ^[A-Za-z0-9._-]+$ ]]; then
	echo "XCLIPSEN_SIM_LABEL may only contain letters, digits, '.', '_' and '-'." >&2
	exit 2
fi

base="$root/build/sim-autotest"
suffix="$([[ "$slot" == 2 ]] && echo "-2" || true)"
run_dir="$base/run$suffix"
world="$run_dir/saves/$level_id"
template="$base/$template_name"
out_dir="$base/$label"
auth_file="$base/Xauthority$suffix"
window_size="${XCLIPSEN_WINDOW_SIZE:-854x480}"
timeout_s="${XCLIPSEN_TIMEOUT:-$(( seconds + 420 ))}"

# Only processes this script started for this worktree: our Xvfb (its auth file, up to the end: the other slot's begins the same)
# and the client (its run dir).
kill_leftovers() {
	pkill -f -- "Xvfb .*-auth $auth_file\$" 2>/dev/null || true
	local pid
	for pid in $(pgrep -f -- "fabric.dli.config=$root/" 2>/dev/null || true); do
		if [[ "$(readlink "/proc/$pid/cwd" 2>/dev/null)" == "$run_dir" ]]; then
			kill "$pid" 2>/dev/null || true
		fi
	done
}
kill_leftovers
trap kill_leftovers EXIT

mkdir -p "$run_dir/saves" "$out_dir"

# Every run starts from the same world: the template saved after the first run that built it from the terrain.
if [[ "${XCLIPSEN_SIM_FRESH_WORLD:-0}" == 1 || ! -d "$template" ]]; then
	fresh=1
else
	fresh=0
fi
case "$world" in "$run_dir"/saves/galatea_test | "$run_dir"/saves/dwarven_test | "$run_dir"/saves/travel_"${XCLIPSEN_SIM_ISLAND:-}") ;; *) echo "Unexpected world path $world" >&2; exit 2 ;; esac
rm -rf -- "$world"
if (( fresh == 0 )); then
	cp -a -- "$template" "$world"
	rm -f -- "$world/session.lock" "$world/xclipsen_testmod_settings.json"
	if [[ -n "${XCLIPSEN_SIM_SETTINGS:-}" ]]; then
		cp -- "$XCLIPSEN_SIM_SETTINGS" "$world/xclipsen_testmod_settings.json"
	fi
elif [[ -n "${XCLIPSEN_SIM_SETTINGS:-}" ]]; then
	echo "XCLIPSEN_SIM_SETTINGS needs the saved template world; run once without it first." >&2
	exit 2
fi

terrain="${XCLIPSEN_SIM_TERRAIN:-}"
if [[ -z "$terrain" && -d "$default_terrain" ]]; then
	terrain="$default_terrain"
fi
if [[ "$scenario" == mining && $fresh == 1 && -z "$terrain" ]]; then
	echo "The mining scenario needs the Dwarven Mines terrain: merge it into data/dwarven-region (docs/testing.md) or set XCLIPSEN_SIM_TERRAIN." >&2
	exit 2
fi

if (( travels == 1 && fresh == 1 )) && [[ -z "$terrain" ]]; then
	echo "The trips need the island's terrain in $default_terrain (docs/testing.md) or XCLIPSEN_SIM_TERRAIN." >&2
	exit 2
fi

if (( travels == 1 )); then
	echo "Terrain: $terrain, checksum $(cat -- "$terrain"/*.mca | md5sum | cut -c1-8)"
fi

# Light client settings for software rendering; no first-launch screens that would keep the title screen away.
if [[ ! -f "$run_dir/options.txt" ]]; then
	cat > "$run_dir/options.txt" <<-'EOF'
		onboardAccessibility:false
		skipMultiplayerWarning:true
		joinedFirstServer:true
		tutorialStep:none
		pauseOnLostFocus:false
		renderDistance:10
		simulationDistance:10
		enableVsync:false
		graphicsMode:0
		renderClouds:"false"
		particles:2
		entityShadows:false
		biomeBlendRadius:0
		mipmapLevels:0
		ao:false
		soundCategory_master:0.0
	EOF
fi
# Also in a run directory of an earlier version: enough frames for the bot's per-frame camera, and no AFK limit (vanilla
# drops to 30 fps after a minute without real input, to 10 fps after ten). Nothing but the player moves on the trips, so the
# server need not look after more chunks than it must; the view stays as far as it is, the walker plans over what it sees. Mobs move
# as far as the simulation goes.
sed -i '/^maxFps:/d; /^inactivityFpsLimit:/d; /^simulationDistance:/d' "$run_dir/options.txt"
printf '%s\n' 'maxFps:120' 'inactivityFpsLimit:"minimized"' "simulationDistance:$( [[ "$scenario" == travel || "$scenario" == divan || "$scenario" == fairysouls ]] && echo 5 || echo 10)" >> "$run_dir/options.txt"

# The Route Miner plans with the Mining Speed and Mining Spread the mod once read in the SkyBlock menu (MiningSpreadFeature);
# the simulation has no such menu.
stats="$run_dir/config/Xclipsen/mining-spread/model.json"
rm -f -- "$stats"
if [[ "$scenario" == mining && "${XCLIPSEN_SIM_MINER:-auto}" == route ]]; then
	[[ "${XCLIPSEN_SIM_SET:-}" =~ (^|,)miningSpeed=([0-9]+) ]] && speed="${BASH_REMATCH[2]}" || speed=3000
	[[ "${XCLIPSEN_SIM_SET:-}" =~ (^|,)miningSpread=([0-9]+) ]] && spread="${BASH_REMATCH[2]}" || spread=0
	mkdir -p "${stats%/*}"
	printf '{"schemaVersion":4,"menuSpeed":%s,"menuSpread":%s}\n' "$speed" "$spread" > "$stats"
fi

width="${window_size%x*}"
height="${window_size#*x}"
xmx=2G
(( travels == 0 )) || xmx=1200m
[[ "$scenario" != mobs && ( "$scenario" != fairysouls || -z "$XCLIPSEN_SIM_ISLANDS" ) ]] || xmx=1536m
latency="${XCLIPSEN_SIM_LATENCY:-$([[ "$scenario" == fairysouls ]] && echo 1 || echo 3)}"
gradle_args=(
	runTestmodAuto --console=plain
	# Never upload a build into the privat release channel from a sim run (jar's uploadPrivateBuild finalizer).
	-PskipUpload
	"-PautotestSeconds=$seconds"
	"-PautotestLatency=$latency"
	"-PtestmodAutoRunDir=$run_dir"
	"-PtestmodAutoXmx=${XCLIPSEN_CLIENT_XMX:-$xmx}"
	"-PtestmodAutoGraphicsBackend=${XCLIPSEN_GRAPHICS_BACKEND:-OPENGL}"
)
[[ -n "${XCLIPSEN_SIM_VARIATION:-}" ]] && gradle_args+=("-PautotestVariation=$XCLIPSEN_SIM_VARIATION")
if [[ "$scenario" == mining ]]; then
	gradle_args+=(-PtestmodWorld=dwarven -PautotestScenario=mining "-PautotestMiner=${XCLIPSEN_SIM_MINER:-auto}")
	[[ -n "$terrain" ]] && gradle_args+=("-PtestmodDwarvenRegionDir=$terrain")
	[[ -n "${XCLIPSEN_SIM_SET:-}" ]] && gradle_args+=("-PautotestSet=$XCLIPSEN_SIM_SET")
	[[ -n "${XCLIPSEN_SIM_GOURMAND_AT:-}" ]] && gradle_args+=("-PautotestGourmandAt=$XCLIPSEN_SIM_GOURMAND_AT")
	[[ -n "${XCLIPSEN_SIM_PORTAL_AT:-}" ]] && gradle_args+=("-PautotestPortalAt=$XCLIPSEN_SIM_PORTAL_AT")
	[[ -n "${XCLIPSEN_SIM_INVENTORY_AT:-}" ]] && gradle_args+=("-PautotestInventoryAt=$XCLIPSEN_SIM_INVENTORY_AT")
	[[ -n "${XCLIPSEN_SIM_MINER_CONFIG:-}" ]] && gradle_args+=("-PautotestMinerConfig=$XCLIPSEN_SIM_MINER_CONFIG")
	case "${XCLIPSEN_SIM_COMMISSIONS:-0}" in
		1) gradle_args+=("-PautotestCommissions=true") ;;
		glacite|peridot) gradle_args+=("-PautotestCommissions=$XCLIPSEN_SIM_COMMISSIONS") ;;
	esac
	[[ -n "${XCLIPSEN_SIM_WALK:-}" ]] && gradle_args+=("-PautotestWalk=$XCLIPSEN_SIM_WALK")
	[[ -n "${XCLIPSEN_SIM_DUMMY:-}" ]] && gradle_args+=("-PautotestDummy=$XCLIPSEN_SIM_DUMMY")
	[[ -n "${XCLIPSEN_SIM_MINED:-}" ]] && gradle_args+=("-PautotestMined=$XCLIPSEN_SIM_MINED")
	start_at="${XCLIPSEN_SIM_START_AT--55.5,143,137.5}"
	[[ -n "$start_at" ]] && gradle_args+=("-PautotestStartAt=$start_at")
elif (( travels == 1 )); then
	gradle_args+=("-PtestmodWorld=$level_id" "-PautotestScenario=$scenario" "-PtestmodBobbyRegionDir=$terrain")
	if [[ "$scenario" == divan ]]; then
		gradle_args+=("-PautotestStartAt=${XCLIPSEN_SIM_START_AT:-668.5,65,301.5}")
		[[ -n "${XCLIPSEN_SIM_SET:-}" ]] && gradle_args+=("-PautotestSet=$XCLIPSEN_SIM_SET")
	elif [[ "$scenario" == mobs || "$scenario" == fairysouls ]]; then
		[[ -n "${XCLIPSEN_SIM_START_AT:-}" ]] && gradle_args+=("-PautotestStartAt=$XCLIPSEN_SIM_START_AT")
		[[ -n "${XCLIPSEN_SIM_SET:-}" ]] && gradle_args+=("-PautotestSet=$XCLIPSEN_SIM_SET")
		[[ "$scenario" == fairysouls && -n "${XCLIPSEN_SIM_MINER_CONFIG:-}" ]] && gradle_args+=("-PautotestMinerConfig=$XCLIPSEN_SIM_MINER_CONFIG")
	fi
else
	[[ -n "$terrain" ]] && gradle_args+=("-PtestmodBobbyRegionDir=$terrain")
	[[ -n "${XCLIPSEN_SIM_START_AT:-}" ]] && gradle_args+=("-PautotestStartAt=$XCLIPSEN_SIM_START_AT")
fi
[[ -n "${XCLIPSEN_SIM_DUMP_TERRAIN:-}" ]] && gradle_args+=("-PautotestDumpTerrain=$(realpath -m "$XCLIPSEN_SIM_DUMP_TERRAIN")")
[[ "${XCLIPSEN_SIM_RENDER:-0}" == 1 ]] && gradle_args+=("-PautotestRenderWorld=true")
[[ "${XCLIPSEN_SIM_JFR:-0}" == 1 ]] && gradle_args+=("-PtestmodAutoJfr=$out_dir/client.jfr")
[[ -n "${XCLIPSEN_SIM_FOLLOW:-}" ]] && gradle_args+=("-PautotestFollowBullet=$XCLIPSEN_SIM_FOLLOW")
[[ -n "${XCLIPSEN_SIM_CLICK_DISTANCE:-}" ]] && gradle_args+=("-PautotestClickDistance=$XCLIPSEN_SIM_CLICK_DISTANCE")

export LIBGL_ALWAYS_SOFTWARE="${LIBGL_ALWAYS_SOFTWARE:-1}"
export LP_NUM_THREADS="${LP_NUM_THREADS:-4}"
export VK_DRIVER_FILES="${VK_DRIVER_FILES:-/usr/share/vulkan/icd.d/lvp_icd.json}"

log_file="$out_dir/gradle.log"
launch_file="$out_dir/launch"
echo "Sim run '$label' ($scenario): ${seconds}s bot time, latency $latency, variation ${XCLIPSEN_SIM_VARIATION:-default}," \
	"$( (( fresh )) && echo "fresh world from ${terrain:-the testmod default}" || echo "template world")"
start_s=$SECONDS
# So that every log written from here on is this run's.
rm -f -- "$run_dir/logs/latest.log" "$out_dir/client.log"
started="$out_dir/started"
touch -- "$started"
set +e
{
	# Gradle only builds and says how to start the client: a daemon that waits for it keeps 2 GB. Two runs of one worktree build in turn.
	flock "$base/build.lock" "$root/gradlew" -p "$root" "${gradle_args[@]}" "-PtestmodAutoLaunchFile=$launch_file" &&
		mapfile -d '' -t launch < "$launch_file" && cd "$run_dir" &&
		exec xvfb-run --auto-servernum --server-num="$(( 99 * slot ))" --auth-file="$auth_file" --server-args="-screen 0 ${width}x${height}x24" \
			timeout --signal=INT --kill-after=60 "$timeout_s" "${launch[@]}"
} > "$log_file" 2>&1 &
run_pid=$!
tail -n +1 --pid="$run_pid" -f "$log_file" 2>/dev/null \
	| grep --line-buffered -E '\[AutoTest|\[Trips\] CLOCK|\[Trips[^]]*\] (START|TRIP|FINISHED)|\[TerrainDump\]|\[MiningSim\] (RUN|CHAT)|\[MobRun[^]]*\] (START|SEEN|STOP|RESTART|FALL|PERF|FINISHED)|\[SoulRun[^]]*\] (START|RUN|END)|\[SimFairySouls\] (START|ANSWER|DEATH|RUN)|BUILD (SUCCESSFUL|FAILED)|What went wrong' || true
wait "$run_pid"
status=$?
set -e
echo "Finished in $(( SECONDS - start_s )) s with exit code $status."

if [[ -f "$run_dir/logs/latest.log" ]]; then
	# At midnight the client packs the log so far away as <date>-<number>.log.gz.
	{
		find "$run_dir/logs" -maxdepth 1 -name '2*.log.gz' -newer "$started" -print0 | sort -zV | xargs -0 -r zcat --
		cat -- "$run_dir/logs/latest.log"
	} > "$out_dir/client.log"
fi
rm -f -- "$started"
if (( status == 0 && fresh == 1 && travels == 0 )) && [[ -d "$world" ]]; then
	rm -rf -- "$template"
	cp -a -- "$world" "$template"
	rm -f -- "$template/session.lock" "$template/xclipsen_testmod_settings.json"
	echo "Saved the world as template $template"
fi
if (( status != 0 )); then
	(( status == 124 )) && echo "Timed out after ${timeout_s} s." >&2
	echo "Run failed; last lines of $log_file:" >&2
	tail -n 40 "$log_file" >&2
	exit "$status"
fi
if [[ "$scenario" == travel ]]; then
	exit 0 # scripts/sim-travel.sh reports over all islands.
elif [[ -f "$out_dir/client.log" && "$scenario" == divan ]]; then
	grep -E 'SimDivan\]|xclipsen/DivanTreasureMacro|RUN Divan' "$out_dir/client.log" | tee "$out_dir/report.txt"
elif [[ -f "$out_dir/client.log" && "$scenario" == fairysouls ]]; then
	# The bot's own lines say why it left a soul out; the last ones are the report.
	grep -E 'SimFairySouls\]|\[SoulRun[^]]*\] (START|BOT|RUN|END)|xclipsen(_mod)?/[A-Za-z]*[Ff]airy-?[Ss]oul|\[TravelSim\] (PORTAL|.* is sent)|\[CHAT\] \[Auto Fairy Souls\]' "$out_dir/client.log" | tee "$out_dir/report.txt" || true
	# After a move of the server (soulStrayAt, soulStrayLeaving) a failsafe has to stop the bot, else none may.
	strays=0 failsafes=0
	grep -q 'RUN stray:' "$out_dir/report.txt" && strays=1
	grep -q 'stopped (failsafe)' "$out_dir/report.txt" && failsafes=1
	if ! grep -q 'RUN RESULT ok' "$out_dir/report.txt" || grep -qE 'RUN (RESULT|CHECK) FAILED' "$out_dir/report.txt" || (( strays != failsafes )); then
		echo "The run is no good: see the RUN lines above." >&2
		exit 1
	fi
elif [[ -f "$out_dir/client.log" && "$scenario" == mobs ]]; then
	python3 -I "$root/scripts/sim-mobs-report.py" "$out_dir/client.log" | tee "$out_dir/report.txt"
elif [[ -f "$out_dir/client.log" && "$scenario" == mining ]]; then
	python3 -I "$root/scripts/sim-mining-report.py" "$out_dir/client.log" | tee "$out_dir/report.txt"
elif [[ -f "$out_dir/client.log" ]]; then
	python3 -I "$root/scripts/sim-autotest-report.py" "$out_dir/client.log" | tee "$out_dir/report.txt"
fi
