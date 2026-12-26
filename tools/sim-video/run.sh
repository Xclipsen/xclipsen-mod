#!/usr/bin/env bash
# Makes a video of recorded trips of the travel simulation: lists the pictures, lets the real game draw them, joins them.
# Usage: tools/sim-video/run.sh <video.json> <out.mp4> [every n-th picture]
#   video.json   which trips, see tools/sim-video/shots.py; its "island" is the trip list the world is made of
#   every        draws only every n-th picture and makes no video: a quick look at build/video/<name>-test.txt.frames
# Software rendering takes about 6 to 15 pictures a second. Needs ffmpeg and uv.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
video="$(realpath "$1")"
out="$(realpath -m "$2")"
every="${3:-1}"
name="$(basename "$video" .json)"
(( every > 1 )) && name="$name-test"
shots="$root/build/video/$name.txt"
mkdir -p "$root/build/video"
rm -rf -- "$root/build/video/$name.txt.frames"
uv run --no-project --with pillow --with numpy python "$root/tools/sim-video/shots.py" "$video" "$shots" "$every"
read -r island terrain < <(python3 -c 'import json, sys; v = json.load(open(sys.argv[1])); print(v["island"], v["terrain"])' "$video")

XCLIPSEN_SIM_VIDEO="$shots" XCLIPSEN_SIM_SCENARIO=travel XCLIPSEN_SIM_ISLAND="$island" XCLIPSEN_SIM_TERRAIN="$terrain" XCLIPSEN_SIM_RENDER=1 \
	XCLIPSEN_SIM_LABEL="video-$name" XCLIPSEN_WINDOW_SIZE="${XCLIPSEN_WINDOW_SIZE:-960x540}" XCLIPSEN_TIMEOUT="${XCLIPSEN_TIMEOUT:-3000}" \
	LP_NUM_THREADS="${LP_NUM_THREADS:-8}" "$root/scripts/sim-autotest.sh" 1800
grep -F '[Video]' "$root/build/sim-autotest/video-$name/client.log" | tail -n 3
(( every > 1 )) || uv run --no-project --with pillow --with numpy python "$root/tools/sim-video/compose.py" "$video" "$shots" "$out"
