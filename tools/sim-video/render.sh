#!/usr/bin/env bash
# render.sh <video.json> [every n-th picture] : lists the pictures here, draws them on onecom (needs a pushed, committed HEAD) and
# brings them back to build/video/<name>[-test].txt.frames. On netcup itself: run.sh. Look at every 40th picture before all of them.
set -euo pipefail
video="$(realpath "$1")"; every="${2:-1}"; name="$(basename "$video" .json)"; (( every == 1 )) || name="$name-test"
cd "$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
island="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1]))["island"])' "$video")"
branch="$(git rev-parse --abbrev-ref HEAD | tr '/ ' '--')"; far="/root/workspace/.worktrees/xclipsen-mod/$branch"
shots="build/video/$name.txt"; mkdir -p build/video "$shots.frames"
uv run -q --no-project --with pillow --with numpy python tools/sim-video/shots.py "$video" "$shots" "$every"
ssh onecom "mkdir -p $far/build/video && rm -rf $far/$shots.frames $far/$shots.cut"
files=("$shots" "$shots.ways"); [[ ! -f "$shots.cut" ]] || files+=("$shots.cut")
rsync -a "${files[@]}" "onecom:$far/build/video/"
data/tools/onecom-run.sh -- "XCLIPSEN_SIM_VIDEO=$far/$shots XCLIPSEN_SIM_SCENARIO=travel XCLIPSEN_SIM_ISLAND=$island XCLIPSEN_SIM_RENDER=1 XCLIPSEN_SIM_LABEL=video-$name XCLIPSEN_WINDOW_SIZE=960x540 XCLIPSEN_TIMEOUT=3000 LP_NUM_THREADS=6 scripts/sim-autotest.sh 1800; grep -F '[Video]' build/sim-autotest/video-$name/client.log | tail -n 5"
rsync -a --delete "onecom:$far/$shots.frames/" "$shots.frames/"
echo "$(ls "$shots.frames" | wc -l) of $(wc -l < "$shots") pictures"
