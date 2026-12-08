#!/usr/bin/env bash
# Runs the Hideonleaf bot unattended in the testmod's fake Hypixel (`runTestmodAuto`) on a virtual X display (Xvfb,
# Mesa software rendering) and prints its run statistics. See docs/hideonleaf-planner.md.
#
# Usage: scripts/sim-autotest.sh [seconds]      (bot run time, default 300)
#
# Environment (all optional):
#   XCLIPSEN_SIM_LABEL          name of the run; output in build/sim-autotest/<label>/ (default: sim-<unix time>)
#   XCLIPSEN_SIM_LATENCY        input latency in ticks; AutoTest adds a jitter of 0-1 (default 3: the Hypixel round trip)
#   XCLIPSEN_SIM_VARIATION      macro route/target variation 0..1 (default: the macro default)
#   XCLIPSEN_SIM_TERRAIN        Bobby world folder with the Galatea regions for a fresh world
#                               (default: data/galatea-region when it exists, else the testmod default on lab)
#   XCLIPSEN_SIM_FRESH_WORLD    1 = build the test world from the terrain again (default: reuse the saved template)
#   XCLIPSEN_SIM_DUMP_TERRAIN   write the planner terrain dump (TerrainDump) to this file before the bot starts
#   XCLIPSEN_SIM_START_AT       x,y,z: put the player there on a platform that goes as the bot starts (e.g. above a shaft)
#   XCLIPSEN_SIM_FOLLOW         Follow Bullet for this run: true or false (default: the macro default, false)
#   XCLIPSEN_SIM_CLICK_DISTANCE Click Distance in blocks for this run (default: the macro default, 2.0)
#   XCLIPSEN_SIM_SETTINGS       sim settings file ({"version":1,"settings":{...}}, see SimSettings) for this run;
#                               needs the saved template world (not with XCLIPSEN_SIM_FRESH_WORLD=1)
#   XCLIPSEN_SIM_JFR            1 = record a JFR profile of the client to <output>/client.jfr
#   XCLIPSEN_CLIENT_XMX         client heap (default 2G)
#   XCLIPSEN_WINDOW_SIZE        WIDTHxHEIGHT (default 854x480)
#   XCLIPSEN_GRAPHICS_BACKEND   OPENGL or VULKAN (default OPENGL)
#   XCLIPSEN_TIMEOUT            seconds before the run is aborted (default: run time + 420)
#   XCLIPSEN_GRADLE_LOCK        flock file shared by every Gradle run on this machine (default: $TMPDIR/xclipsen-gradle.lock);
#                               never wrap this script in flock on it yourself
#   XCLIPSEN_LOCK_WAIT          seconds to wait for that lock (default: 7200)
#   XCLIPSEN_MIN_AVAILABLE_MB   abort below this much available RAM, checked after the lock (default: 3584)
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
lock="${XCLIPSEN_GRADLE_LOCK:-${TMPDIR:-/tmp}/xclipsen-gradle.lock}"

# Re-enter this script under the global Gradle lock: the client is as heavy as a build, so they must not overlap.
if [[ "${_XCLIPSEN_SIM_LOCK:-}" != "$lock" ]]; then
	echo "Waiting for the Gradle lock $lock ..."
	exec env _XCLIPSEN_SIM_LOCK="$lock" flock -w "${XCLIPSEN_LOCK_WAIT:-7200}" "$lock" "$0" "$@"
fi

min_available_mb="${XCLIPSEN_MIN_AVAILABLE_MB:-3584}"
available_mb="$(awk '/^MemAvailable:/ { print int($2 / 1024) }' /proc/meminfo)"
if (( available_mb < min_available_mb )); then
	echo "Only ${available_mb} MB RAM available, need ${min_available_mb} MB. Aborting." >&2
	exit 3
fi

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
run_dir="$base/run"
world="$run_dir/saves/galatea_test"
template="$base/world-template"
out_dir="$base/$label"
auth_file="$base/Xauthority"
window_size="${XCLIPSEN_WINDOW_SIZE:-854x480}"
timeout_s="${XCLIPSEN_TIMEOUT:-$(( seconds + 420 ))}"

# Only processes this script started for this worktree: our Xvfb (its auth file) and the client (its run dir).
kill_leftovers() {
	pkill -f -- "Xvfb .*-auth $auth_file" 2>/dev/null || true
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
case "$world" in "$base"/run/saves/galatea_test) ;; *) echo "Unexpected world path $world" >&2; exit 2 ;; esac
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
if [[ -z "$terrain" && -d "$root/data/galatea-region" ]]; then
	terrain="$root/data/galatea-region"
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
		maxFps:60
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

width="${window_size%x*}"
height="${window_size#*x}"
gradle_args=(
	runTestmodAuto --console=plain
	"-PautotestSeconds=$seconds"
	"-PautotestLatency=${XCLIPSEN_SIM_LATENCY:-3}"
	"-PtestmodAutoRunDir=$run_dir"
	"-PtestmodAutoXmx=${XCLIPSEN_CLIENT_XMX:-2G}"
	"-PtestmodAutoGraphicsBackend=${XCLIPSEN_GRAPHICS_BACKEND:-OPENGL}"
)
[[ -n "${XCLIPSEN_SIM_VARIATION:-}" ]] && gradle_args+=("-PautotestVariation=$XCLIPSEN_SIM_VARIATION")
[[ -n "$terrain" ]] && gradle_args+=("-PtestmodBobbyRegionDir=$terrain")
[[ -n "${XCLIPSEN_SIM_DUMP_TERRAIN:-}" ]] && gradle_args+=("-PautotestDumpTerrain=$(realpath -m "$XCLIPSEN_SIM_DUMP_TERRAIN")")
[[ "${XCLIPSEN_SIM_JFR:-0}" == 1 ]] && gradle_args+=("-PtestmodAutoJfr=$out_dir/client.jfr")
[[ -n "${XCLIPSEN_SIM_START_AT:-}" ]] && gradle_args+=("-PautotestStartAt=$XCLIPSEN_SIM_START_AT")
[[ -n "${XCLIPSEN_SIM_FOLLOW:-}" ]] && gradle_args+=("-PautotestFollowBullet=$XCLIPSEN_SIM_FOLLOW")
[[ -n "${XCLIPSEN_SIM_CLICK_DISTANCE:-}" ]] && gradle_args+=("-PautotestClickDistance=$XCLIPSEN_SIM_CLICK_DISTANCE")

export LIBGL_ALWAYS_SOFTWARE="${LIBGL_ALWAYS_SOFTWARE:-1}"
export LP_NUM_THREADS="${LP_NUM_THREADS:-4}"
export VK_DRIVER_FILES="${VK_DRIVER_FILES:-/usr/share/vulkan/icd.d/lvp_icd.json}"

log_file="$out_dir/gradle.log"
echo "Sim run '$label': ${seconds}s bot time, latency ${XCLIPSEN_SIM_LATENCY:-3}, variation ${XCLIPSEN_SIM_VARIATION:-default}," \
	"$( (( fresh )) && echo "fresh world from ${terrain:-the testmod default}" || echo "template world")"
start_s=$SECONDS
set +e
xvfb-run --auto-servernum --auth-file="$auth_file" --server-args="-screen 0 ${width}x${height}x24" \
	timeout --signal=INT --kill-after=60 "$timeout_s" "$root/gradlew" -p "$root" "${gradle_args[@]}" \
	> "$log_file" 2>&1 &
run_pid=$!
tail -n +1 --pid="$run_pid" -f "$log_file" 2>/dev/null \
	| grep --line-buffered -E '\[AutoTest|\[TerrainDump\]|BUILD (SUCCESSFUL|FAILED)|What went wrong' || true
wait "$run_pid"
status=$?
set -e
echo "Finished in $(( SECONDS - start_s )) s with exit code $status."

if [[ -f "$run_dir/logs/latest.log" ]]; then
	cp -- "$run_dir/logs/latest.log" "$out_dir/client.log"
fi
if (( status == 0 && fresh == 1 )) && [[ -d "$world" ]]; then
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
if [[ -f "$out_dir/client.log" ]]; then
	python3 -I "$root/scripts/sim-autotest-report.py" "$out_dir/client.log" | tee "$out_dir/report.txt"
fi
