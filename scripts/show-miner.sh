#!/usr/bin/env bash
# Shows one or two runs of a mining bot as a video, side by side (docs/testing.md, "Show a miner").
#
#   scripts/show-miner.sh old/client.log new/client.log                 the old one left ("Heute"), the new one right ("Neu")
#   scripts/show-miner.sh client.log --label "Auto Miner" --from 60 --seconds 30
#   scripts/show-miner.sh --help                                        the rest
#
# The logs come from scripts/sim-autotest.sh with XCLIPSEN_SIM_SCENARIO=mining. Prints the path of the video.
set -euo pipefail
export OPENBLAS_NUM_THREADS=1  # as in show-trip.sh
exec uv run -q --no-project --with pillow --with numpy python -W ignore::UserWarning:multiprocessing.resource_tracker "$(dirname "$0")/../tools/sim-video/miner.py" "$@"
