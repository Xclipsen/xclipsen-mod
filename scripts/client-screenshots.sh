#!/usr/bin/env bash
# Starts the Minecraft client headless (Xvfb + Mesa software rendering), opens the requested mod screens
# through the client game test in src/gametest and saves PNGs. See docs/testing.md.
#
# Usage: scripts/client-screenshots.sh [target,target,...|all|list]     (default: title,config)
#
# Environment (all optional):
#   XCLIPSEN_SCREENSHOT_DIR    output folder (default: build/client-screenshots)
#   XCLIPSEN_GUI_SCALES        e.g. "2" or "1,2,3"; 0 = auto (default: 2)
#   XCLIPSEN_WINDOW_SIZE       WIDTHxHEIGHT (default: 1280x720)
#   XCLIPSEN_SETTLE_TICKS      client ticks to wait before each shot (default: 5)
#   XCLIPSEN_GRAPHICS_BACKEND  OPENGL or VULKAN (default: OPENGL; Minecraft's own default probes Vulkan too)
#   XCLIPSEN_CLIENT_XMX        client heap (default: 2G)
#   XCLIPSEN_TIMEOUT           seconds before the run is aborted (default: 600)
#   XCLIPSEN_GRADLE_LOCK       flock file shared by every Gradle run on this machine
#                              (default: $TMPDIR/xclipsen-gradle.lock; inside a build queue that sets SCHWER_LAUF a
#                              file of this worktree); never wrap this script in flock on it yourself
#   XCLIPSEN_LOCK_WAIT         seconds to wait for that lock (default: 3600)
#   XCLIPSEN_MIN_AVAILABLE_MB  abort below this much available RAM, checked after the lock (default: 3072)
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
lock="${TMPDIR:-/tmp}/xclipsen-gradle.lock"
# A build queue (it sets SCHWER_LAUF) already starts a run only when memory and cores allow it. Only runs of the same
# worktree still exclude each other there, because they share build/.
if [[ -n "${SCHWER_LAUF:-}" ]]; then
	mkdir -p "$root/.gradle"
	lock="$root/.gradle/client-screenshots.lock"
fi
lock="${XCLIPSEN_GRADLE_LOCK:-$lock}"

# Re-enter this script under the Gradle lock: the client is as heavy as a build, so they must not overlap.
if [[ "${_XCLIPSEN_SCREENSHOTS_LOCK:-}" != "$lock" ]]; then
	echo "Waiting for the Gradle lock $lock ..."
	exec env _XCLIPSEN_SCREENSHOTS_LOCK="$lock" flock -w "${XCLIPSEN_LOCK_WAIT:-3600}" "$lock" "$0" "$@"
fi

min_available_mb="${XCLIPSEN_MIN_AVAILABLE_MB:-3072}"
available_mb="$(awk '/^MemAvailable:/ { print int($2 / 1024) }' /proc/meminfo)"
if (( available_mb < min_available_mb )); then
	echo "Only ${available_mb} MB RAM available, need ${min_available_mb} MB. Aborting." >&2
	exit 3
fi

out_dir="$(realpath -m "${XCLIPSEN_SCREENSHOT_DIR:-$root/build/client-screenshots}")"
state_dir="$root/build/client-screenshots-run"
run_dir="$root/build/run/clientGameTest"
auth_file="$state_dir/Xauthority"
log_file="$state_dir/client.log"
window_size="${XCLIPSEN_WINDOW_SIZE:-1280x720}"
timeout_s="${XCLIPSEN_TIMEOUT:-600}"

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

mkdir -p "$out_dir" "$state_dir"
started_marker="$state_dir/started"
touch "$started_marker"

export XCLIPSEN_SCREENSHOTS="${1:-${XCLIPSEN_SCREENSHOTS:-title,config}}"
export XCLIPSEN_SCREENSHOT_DIR="$out_dir"
export XCLIPSEN_WINDOW_SIZE="$window_size"
# Software rendering: llvmpipe for OpenGL, lavapipe for Vulkan.
export LIBGL_ALWAYS_SOFTWARE="${LIBGL_ALWAYS_SOFTWARE:-1}"
export LP_NUM_THREADS="${LP_NUM_THREADS:-4}"
# A silent audio device, so the sound engine starts (the Sound Manager target reads its gains).
export ALSOFT_DRIVERS="${ALSOFT_DRIVERS:-null}"
export VK_DRIVER_FILES="${VK_DRIVER_FILES:-/usr/share/vulkan/icd.d/lvp_icd.json}"

gradle_args=(
	runClientGameTest --console=plain
	"-PclientGameTestXmx=${XCLIPSEN_CLIENT_XMX:-2G}"
	"-PclientGameTestGraphicsBackend=${XCLIPSEN_GRAPHICS_BACKEND:-OPENGL}"
)

echo "Rendering [$XCLIPSEN_SCREENSHOTS] at ${window_size}, GUI scale(s) ${XCLIPSEN_GUI_SCALES:-2}; full log: $log_file"
start_s=$SECONDS
set +e
xvfb-run --auto-servernum --auth-file="$auth_file" --server-args="-screen 0 ${window_size}x24" \
	timeout --signal=INT --kill-after=60 "$timeout_s" "$root/gradlew" -p "$root" "${gradle_args[@]}" \
	> "$log_file" 2>&1 &
run_pid=$!
tail -n +1 --pid="$run_pid" -f "$log_file" 2>/dev/null \
	| grep --line-buffered -E 'xclipsen_mod_gametest|BUILD (SUCCESSFUL|FAILED)|What went wrong'
wait "$run_pid"
status=$?
set -e

echo "Finished in $(( SECONDS - start_s )) s with exit code $status."
mapfile -t shots < <(find "$out_dir" -maxdepth 1 -name '*.png' -newer "$started_marker" | sort)
if (( ${#shots[@]} > 0 )); then
	echo "Screenshots (${#shots[@]}) in $out_dir:"
	printf '  %s\n' "${shots[@]}"
fi
if (( status != 0 )); then
	(( status == 124 )) && echo "Timed out after ${timeout_s} s." >&2
	echo "Run failed; last lines of $log_file:" >&2
	tail -n 40 "$log_file" >&2
fi
exit "$status"
