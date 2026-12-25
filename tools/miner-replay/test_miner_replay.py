#!/usr/bin/env python3
"""Tests of scripts/miner-replay.py on a made-up log: python3 -I tools/miner-replay/test_miner_replay.py"""
import importlib.util
import os
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'scripts', 'miner-replay.py')
_spec = importlib.util.spec_from_file_location('miner_replay', SCRIPT)
replay = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(replay)


def cam(look, state='MINING', eye='0.500,65.620,0.500'):
    """look: tick -> (yaw, pitch); one sample per tick."""
    return lambda tick: f'CAM st={state} e={eye} g=1 s=0 k=- f=50:{look(tick)[0]:.2f}/{look(tick)[1]:.2f}'


def turn(tick):
    """Looks along +z until tick 130, swings to -90 (+x) by 135, on to -100 at 136 and back to -90 at 137."""
    if tick <= 130:
        return 0.0, 0.0
    if tick <= 135:
        return -18.0 * (tick - 130), 0.0
    return (-100.0, 0.0) if tick == 136 else (-90.0, 0.0)


EVENTS = {
    100: ['START Commission Macro at (0.50,64.00,0.50) island=X area=\'Y\'', 'REPLAY v1 module=Commission Macro mod=1.2.3 speed=2466',
          'TARGET 0, 65, 3 glacite ticks=20 score=1.00 vis=1.00 restart=NONE aim=(0.50,65.62,3.00) eye=(0.50,65.62,0.50)'],
    102: ['DIG started on 0, 65, 3 2t after the target'],
    130: ['BLK 0,65,3 bedrock', 'BROKEN 0, 65, 3 glacite by the dig in 28t (expected 26) next=3, 65, 0', 'HESITATE 3t before a 90.00deg turn to 3, 65, 0',
          'TARGET 3, 65, 0 glacite ticks=20 score=1.00 vis=1.00 restart=NONE aim=(3.00,65.62,0.50) eye=(0.50,65.62,0.50)'],
    140: ['DIG started on 3, 65, 0 10t after the target'],
    160: ['BROKEN 3, 65, 0 glacite by the dig in 20t (expected 20) next=none', 'STATE MINING -> WAITING (no visible target (0 in reach))'],
    170: ['STATE WAITING -> WALKING (walking to glacite)'],
    172: ['WALK WARP #1 start 10,70,10 saves 12.00'],
    190: ["WALK WARP #1 failed teleported to 10.50,70.13,10.50 instead", "STOP 'teleported' (failsafe) in WALKING | running=true"],
}


def story(events=EVENTS, look=turn, last=189):
    camera = cam(look)
    lines = []
    for tick in range(min(events), last + 2):
        lines += [f'[00:00:00] [Render thread/INFO] (x) [AMDBG t={tick}] {text}' for text in events.get(tick, [])]
        if look is not None and tick <= last:
            lines.append(f'12:41:36.496 [AMDBG t={tick}] {camera(tick)}')
    with tempfile.NamedTemporaryFile('w', suffix='.log', delete=False) as handle:
        handle.write('\n'.join(lines))
    try:
        runs = replay.parse(handle.name)
    finally:
        os.unlink(handle.name)
    return replay.Story(runs[0])


class Numbers(unittest.TestCase):
    def setUp(self):
        self.story = story()
        self.numbers = replay.numbers(self.story)

    def test_run(self):
        run = self.story.run
        self.assertEqual((run.start, run.end, run.stop_cause, run.mod, run.speed), (100, 190, 'failsafe', '1.2.3', '2466'))
        self.assertEqual(len(run.cam), 90)

    def test_every_tick_has_one_category(self):
        self.assertEqual(len(self.story.category), 90)
        self.assertEqual(self.numbers['ticks'], {'dig': 48, 'aim': 12, 'ability': 0, 'walk': 2, 'warp': 18, 'wait': 10, 'futile': 0})
        self.assertAlmostEqual(sum(self.numbers['shares'].values()), 100.0)

    def test_pace(self):
        self.assertAlmostEqual(self.numbers['mined_per_min'], 2 / (90 / 1200))
        self.assertAlmostEqual(self.numbers['pause'], 0.5)
        self.assertAlmostEqual(self.numbers['dig_time'], 1.2)
        self.assertAlmostEqual(self.numbers['hesitate_cost'], 0.15)

    def test_camera(self):
        # 100 degrees there, 10 back, 90 needed.
        self.assertAlmostEqual(self.numbers['turn_waste'], 100 * 20 / 110, places=1)
        self.assertAlmostEqual(self.numbers['turn_per_block'], 55.0, places=1)
        self.assertAlmostEqual(self.numbers['turn_speed'], 180.0, places=1)
        self.assertEqual(self.numbers['overshoots'], 1)

    def test_failsafe_belongs_to_the_warp(self):
        warp = self.story.warps[0]
        self.assertEqual((warp.kind, warp.cell, warp.outcome, warp.end - warp.start), ('etherwarp', (10, 70, 10), 'stopped', 18))
        self.assertEqual((self.numbers['warps_failed'], self.numbers['stops']), (1, 1))

    def test_gaps(self):
        self.assertEqual(self.story.gaps, [(100, 102), (130, 140), (160, 190)])
        self.assertEqual(replay.gap_text(self.story, 160, 190), '1 Warp, davon 1 gescheitert, warten auf Ziel oder Weg, laufen')

    def test_without_camera_lines(self):
        numbers = replay.numbers(story(look=None))
        self.assertIsNone(numbers['turn_waste'])
        self.assertAlmostEqual(numbers['pause'], 0.5)

    def test_a_block_that_never_breaks_is_wasted_time(self):
        events = {**{tick: lines for tick, lines in EVENTS.items() if tick <= 102},
                  150: ['EXCLUDE 0, 65, 3 for 400t: not broken after 48t (expected 26)', 'DROP 0, 65, 3: not broken after 48t (expected 26)']}
        dropped = story(events, last=155)
        self.assertEqual(dropped.digs[0].outcome, 'given_up')
        self.assertEqual(replay.numbers(dropped)['ticks']['futile'], 48)


class Camera(unittest.TestCase):
    def test_samples_fill_the_tick_and_hold_over_a_gap(self):
        run = replay.Run(10)
        replay._samples(run, 10, None, '20:0.00/0.00,40:5.00/0.00')
        replay._samples(run, 20, 10, '500:90.00/0.00')
        self.assertEqual(run.samples, [(9.5, 0.0, 0.0), (10.0, 5.0, 0.0), (19.5, 5.0, 0.0), (20.0, 90.0, 0.0)])

    def test_angles(self):
        self.assertAlmostEqual(replay.angle(0, 0, 90, 0), 90.0)
        self.assertAlmostEqual(replay.angle(10, -90, 200, -90), 0.0)
        yaw, pitch = replay.rotation_to(1, 0, 0)
        self.assertAlmostEqual(yaw, -90.0)
        self.assertAlmostEqual(pitch, 0.0)


class Blocks(unittest.TestCase):
    def test_heights(self):
        self.assertEqual(replay.boxes_of('snow', {}), ((0, 0, 0, 16, 2, 16),))
        self.assertEqual(replay.boxes_of('snow', {'layers': '3'}), ((0, 0, 0, 16, 6, 16),))
        self.assertEqual(replay.boxes_of('snow', {'layers': '8'}), replay.FULL)
        self.assertEqual(replay.boxes_of('stone_brick_slab', {'type': 'top'}), ((0, 8, 0, 16, 16, 16),))

    def test_stairs(self):
        self.assertEqual(replay.boxes_of('stone_brick_stairs', {}), ((0, 0, 0, 16, 8, 16), (0, 8, 0, 16, 16, 8)))
        # Outer left of north keeps the north-west corner, inner left adds the south-west one.
        self.assertEqual(replay.stairs({'shape': 'outer_left'})[1:], ((0, 8, 0, 8, 16, 8),))
        self.assertEqual(replay.stairs({'shape': 'inner_left'})[1:], ((0, 8, 0, 16, 16, 8), (0, 8, 8, 8, 16, 16)))

    def test_every_colour_is_a_hex_colour(self):
        for name in ('packed_ice', 'brown_stained_glass_pane', 'light_gray_terracotta', 'dark_oak_stairs', 'stone_brick_slab', 'oak_leaves', 'what_is_this'):
            paint, pattern = replay.colour(name)
            self.assertEqual(len(bytes.fromhex(paint)), 3)
            self.assertIn(pattern, range(6))


if __name__ == '__main__':
    unittest.main()
