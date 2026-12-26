#!/usr/bin/env bash
# draw.sh <data folder> <installation> <island>: this machine's one drawing client, open on the island. It stays open for the next video
# and ends by itself after some idle minutes (SimVideo). Prints warm, started, busy (it still draws on another island) or full (no memory).
set -euo pipefail
data="$1" home="$1/show-trip/install/$2" island="$3" work="$1/show-trip/client"
mkdir -p "$work/jobs"
exec 9> "$work/lock"; flock 9
pid="$(cat "$work/pid" 2>/dev/null || true)"
if [[ -n "$pid" ]] && grep -qs -- "$work/arguments" "/proc/$pid/cmdline"; then
	if [[ "$(cat "$work/on")" == "$2 $island" && ! -e "$work/jobs/stop" ]]; then echo warm; exit 0; fi
	# Another island: once its last job is done.
	for job in "$work"/jobs/*.job "$work"/jobs/*.taken; do
		if [[ -e "$job" && ! -e "${job%.*}.done" ]]; then echo busy; exit 0; fi
	done
	touch "$work/jobs/stop"
	for (( i = 0; i < 100; i++ )); do kill -0 "$pid" 2>/dev/null || break; sleep 0.1; done
	kill -9 "$pid" 2>/dev/null || true
fi
# earlyoom acts when 15 % of what is not in /tmp or the kernel are left; the client takes up to 3 GB.
read -r limit free < <(awk '/^AnonPages/ { a = $2 } /^MemAvailable/ { f = $2 } END { print int((a + f) * 0.15 / 1024), int(f / 1024) }' /proc/meminfo)
if (( free < limit + ${XCLIPSEN_DRAW_MB:-3000} )); then echo "full ($free MB free)"; exit 0; fi
# Two installations stay: the one of another branch may still draw.
touch "$home"; ls -dt "$1"/show-trip/install/*[^w] | tail -n +3 | xargs -r rm -rf --
rm -rf -- "$work/jobs" "$work/run/saves" "$work/run/logs"; mkdir -p "$work/jobs" "$work/run/saves"
cat > "$work/run/options.txt" <<-EOF
	onboardAccessibility:false
	skipMultiplayerWarning:true
	joinedFirstServer:true
	tutorialStep:none
	pauseOnLostFocus:false
	renderDistance:${XCLIPSEN_DRAW_CHUNKS:-5}
	simulationDistance:5
	maxFps:260
	inactivityFpsLimit:"minimized"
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
regions="$data/islands/$island"; [[ -d "$regions" ]] || regions="$data/$island-region"
sed "s#@ISLAND@#$island#; s#@REGIONS@#$regions#" "$home/arguments" > "$work/arguments"
echo "$2 $island" > "$work/on"
# EGL: GLX finds no picture format on netcup, and Vulkan spends most of its time making image views.
export SDL_VIDEO_FORCE_EGL=1 XCLIPSEN_SIM_VIDEO="$work/jobs" XCLIPSEN_TRIP_DIR="$data/research/pathfinding/islands/cross" LIBGL_ALWAYS_SOFTWARE=1 LP_NUM_THREADS="${LP_NUM_THREADS:-3}"
cd "$work/run"
setsid nohup xvfb-run -a --server-args="-screen 0 1280x720x24" bash -c 'echo $$ > "$0/pid"; exec java @"$0/arguments"' "$work" > "$work/client.log" 2>&1 < /dev/null 9>&- &
echo started
