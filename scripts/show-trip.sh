#!/usr/bin/env bash
# Shows how the bot walks a way: a finished video and one line about it, some minutes after the question (docs/testing.md, "Show a trip").
#
#   scripts/show-trip.sh hub 40,70,60 44,119,93 --aotv both --ref origin/feat/x --runs 5
#   scripts/show-trip.sh crimson 90a                a listed trip
#   scripts/show-trip.sh --help                     the rest
#
# Prints the result and the path of the video; how far it is, and a first look after a minute or two, on stderr.
set -euo pipefail
export OPENBLAS_NUM_THREADS=1  # nothing here needs more, and 16 for each of its processes can be more than the machine has left
# It leaves without a clean end of its helpers, which Python would remark on every time.
exec uv run -q --no-project --with pillow --with numpy python -W ignore::UserWarning:multiprocessing.resource_tracker "$(dirname "$0")/../tools/sim-video/show.py" "$@"
