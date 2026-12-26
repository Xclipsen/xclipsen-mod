# A video of the walker on one way, start to finish

The Wizard Tower videos of 2026-12-26 were made with this. On netcup everything but the game itself runs here, the game runs on `onecom`
(`data/tools/onecom-run.sh`, needs a committed and pushed HEAD). `V` is the video file, `N` its name without `.json`.

1. **Goal and start.** `find/blocks.py` prints floors as text, `find/reach.py` the highest places and which of them jumps and ladders lead to.
   The start must be a cell a body stands on, not a pocket in leaves and not a half slab (45.5,107.5,96.5 did not hold), else the trip is skipped or given up at once.
2. **Trip lines** in `src/testmod/resources/xclipsen_testmod_trips/<island>.txt`; the last but one column is `foot` without AOTV.
3. **Record**, one or two trips at a time:
   `data/tools/onecom-run.sh -o build/sim-autotest -- "XCLIPSEN_TRIP_REACH=1.0 XCLIPSEN_TRIP_REPEATS=6 XCLIPSEN_TRIP_SECONDS=1500 XCLIPSEN_TRIP_LABEL=<label> scripts/sim-travel.sh hub 45a,45b"`
   `XCLIPSEN_TRIP_REACH` is how near counts as arrived; the default of 3 blocks ends a climb one floor too low.
   Then `summary.py build/sim-autotest/<label>-hub/client.log`: take the run nearest to the median, not the best.
4. **Video file**: see `videos/`. Copy the client log to `data/videos/` and name it there. In a narrow building `cut` opens it: `box` is taken out of the
   world, `inside` is where the player has to be for it, `back`/`up`/`pitch` place the camera; it looks north, so the box is the south wall and what is before it.
   It also adds the side view and shows the height instead of the best time.
5. **Quick look**: `render.sh $V 40`, then `sheet.py` for the pictures and `preview.py` for the finished layout.
6. **Everything**: `render.sh $V`, then `uv run --no-project --with pillow --with numpy python parts.py $V build/video/$N.txt <out.mp4>`.
7. **Look**: `strip.py` shows a clip tick by tick at the ladders, edges and stops.

## Where the time went (70 minutes)

| What | Minutes | Numbers |
|---|---|---|
| reading the task, tools and docs | 1 | |
| finding goal and start in the map | 5 | own search over the blocks |
| offline trace that did not answer in time | 6 | wasted, was not needed |
| building: trip lines, cut-open view, side view, scripts | 9 | mostly while something recorded |
| waiting for locks | 13 | 1 to 5 per run, 4 of them behind an own recording |
| recording | 23 | 4 runs of 4 to 9 minutes; the first two mostly for nothing: bad start cell, "arrived" 3 blocks too early |
| choosing the camera | 4 | 226 test pictures, 1.2 per second (every jump of the camera loads chunks) |
| rendering | 16 | 1592 pictures in 3:49 (7.0/s), 4832 in 12:20 (6.5/s) |
| composing | 11 | 28 s of video in 5:19 with compose.py; 86 s in 6:10 in three parts at once |
| looking | 5 | |

They overlap, so they add up to more than the hour.

## What to do differently

- Try start and goal with one repeat of one trip (1.5 minutes) before six repeats of eight trips.
- One client: recording and drawing start the game each time (30 to 70 s, plus the lock). Drawing right after recording in the same game saves both.
- Draw the clips in two clients at once, or at 15 pictures a second for the parts far from the subject; a detour through the whole Hub cost two thirds of the pictures.
- Bring the pictures over while they are drawn and compose clip by clip (`parts.py` waits for them).
- The two-pass encoding takes as long as the composing. One pass at a fixed quality is enough for a look.
