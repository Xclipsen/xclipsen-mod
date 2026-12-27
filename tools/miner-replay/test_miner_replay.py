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
    130: ['BLK 0,65,3 air', 'BROKEN 0, 65, 3 glacite by the dig in 28t (expected 26) next=3, 65, 0', 'HESITATE 3t before a 90.00deg turn to 3, 65, 0',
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

    def test_digs_that_take_longer_than_needed(self):
        # 28 ticks instead of 26, the other one right on time.
        self.assertAlmostEqual(self.numbers['dig_extra'], 100 * 2 / 90)

    def test_mining_spread(self):
        self.assertEqual(self.numbers['spread_per_min'], 0)
        near = ['BLK 1,65,3 air', 'BLK 0,66,3 air', 'BLK 1,66,3 packed_ice', 'BLK 9,65,3 air']
        seen = replay.numbers(story({**EVENTS, 130: near + EVENTS[130]}))
        self.assertAlmostEqual(seen['spread_per_min'], 2 / (90 / 1200))
        self.assertAlmostEqual(seen['ore_per_min'], 4 / (90 / 1200))
        # The sim server's own count wins.
        run = replay.Run(0)
        replay._sim_line(run, 5, 'BREAK mithril light_blue_wool at -56, 142, 137 required=5t observed=5t carried=0 resumed=0 spread=3')
        self.assertEqual(replay.spread_blocks(run), 3)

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

    def test_a_dig_goes_on_across_a_stale_click(self):
        events = dict(EVENTS)
        events[110] = ['STALE dig on 0, 65, 3 (crosshair elsewhere)', 'RESTART click on 0, 65, 3']
        stale = story(events)
        self.assertEqual(replay.numbers(stale)['ticks'], self.numbers['ticks'])
        self.assertEqual([(dig.start, dig.end, dig.outcome) for dig in stale.digs], [(102, 130, 'broken'), (140, 160, 'broken')])

    def test_a_break_without_its_start_line_still_counts(self):
        events = dict(EVENTS)
        del events[102]
        self.assertEqual(replay.numbers(story(events))['ticks']['dig'], 48)

    def test_a_block_that_never_breaks_is_wasted_time(self):
        events = {**{tick: lines for tick, lines in EVENTS.items() if tick <= 102},
                  150: ['EXCLUDE 0, 65, 3 for 400t: not broken after 48t (expected 26)', 'DROP 0, 65, 3: not broken after 48t (expected 26)']}
        dropped = story(events, last=155)
        self.assertEqual(dropped.digs[0].outcome, 'given_up')
        self.assertEqual(replay.numbers(dropped)['ticks']['futile'], 48)


class FlowOfCameraAndFeet(unittest.TestCase):
    """60 pictures, 2 s: the camera glides 60 deg/s but stands for 0.5 s, the body moves with the key down."""

    def setUp(self):
        self.pictures, yaw, x = [], 0.0, 0.0
        for at in range(61):
            self.pictures.append((yaw, 0.0, x, 0.0, 10 <= at < 25 or 27 <= at < 30 or 50 <= at < 56))
            yaw += 0.0 if 20 <= at < 35 else 2.0
            x += 2.0 / 30 if 10 <= at < 32 or 50 <= at < 60 else 0.0

    def test_numbers(self):
        values = replay.Flow([self.pictures]).numbers()
        self.assertAlmostEqual(values['cam_rest'], 25.0)
        self.assertAlmostEqual(values['cam_rest_p99'], 0.5)
        self.assertAlmostEqual(values['cam_p50'], 60.0)
        self.assertAlmostEqual(values['moving'], 100 * 32 / 60)
        # The key let go for two pictures is still the same burst; its way goes on while the body rolls out.
        self.assertAlmostEqual(values['bursts_per_min'], 60.0)
        self.assertAlmostEqual(values['burst_time_max'], 20 / 30)
        self.assertEqual([round(way, 3) for _, way in replay.Flow([self.pictures]).bursts], [1.467, 0.667])

    def test_a_break_in_the_pictures_is_no_movement(self):
        values = replay.Flow([[(0.0, 0.0, 0.0, 0.0, False)] * 31, [(180.0, 0.0, 50.0, 0.0, False)] * 31]).numbers()
        self.assertEqual((values['cam_p95'], values['moving'], values['bursts_per_min'], values['burst_time']), (0.0, 0.0, 0.0, None))
        self.assertAlmostEqual(values['cam_rest_p99'], 1.0)

    def test_the_bot_is_read_like_a_video(self):
        # 40 ticks at 3 degrees a tick are 60 deg/s; other states than MINING do not count.
        log = story(look=lambda tick: (3.0 * (tick - 100), 0.0), last=140)
        values = replay.flow_of_run(log.run).numbers()
        self.assertAlmostEqual(values['cam_p50'], 60.0, places=0)
        self.assertEqual(values['cam_rest'], 0.0)
        self.assertEqual(replay.flow_of_run(story(look=turn, last=140).run).numbers()['moving'], 0.0)

    def test_the_crosshair_on_the_block(self):
        self.assertAlmostEqual(replay.ray_to_block((0.5, 65.62, 0.5), 0.0, 0.0, (0, 65, 3)), 2.5)
        self.assertIsNone(replay.ray_to_block((0.5, 65.62, 0.5), 90.0, 0.0, (0, 65, 3)))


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


class Mined(unittest.TestCase):
    """What a dug block leaves behind, in a room of 6 x 5 x 3 cells around the player: ore at z = 3, stone everywhere else."""

    def terrain(self, ore):
        terrain = replay.Terrain('/nonexistent')
        stone, block = terrain.state('stone'), terrain.state(*ore)
        section = replay.array('H', [stone]) * 4096
        for y in range(5):
            for x in range(6):
                for z in range(3):
                    section[y << 8 | z << 4 | x] = terrain.AIR
                section[y << 8 | 3 << 4 | x] = block
        terrain.decoded[(0, 4, 0)] = section
        return terrain

    def changes(self, terrain, family, *lines):
        """The changes at the first block, dug at tick 30 of the run."""
        events = {tick: [text.replace(' glacite', f' {family}') for text in texts if not text.startswith('BLK')] for tick, texts in EVENTS.items()}
        for tick, block in lines:
            events[tick] = [f'BLK 0,65,3 {block}', *events.get(tick, [])]
        self.run = story(events).run
        self.found = replay.block_changes(self.run, terrain)
        name = lambda state: 'air' if state == terrain.AIR else terrain.states[state][0]
        return [(tick - 100, name(before), name(after)) for tick, x, y, z, before, after in self.found if (x, y, z) == (0, 65, 3)]

    def test_glacite_and_gemstones_leave_a_hole(self):
        for family, ore in (('glacite', ('packed_ice',)), ('gemstone:red', ('red_stained_glass',)), ('gemstone:blue', ('blue_stained_glass_pane', {'north': 'true'}))):
            for lines in ([(130, 'air')], [(130, 'bedrock')], []):
                with self.subTest(ore=ore, lines=lines):
                    self.assertEqual(self.changes(self.terrain(ore), family, *lines), [(30, ore[0], 'air')])

    def test_other_ores_turn_to_bedrock(self):
        for family, ore in (('tungsten', ('clay',)), ('umber', ('terracotta',)), ('mithril', ('prismarine',)), ('titanium', ('polished_diorite',))):
            for lines in ([(130, 'bedrock')], []):
                with self.subTest(ore=ore, lines=lines):
                    self.assertEqual(self.changes(self.terrain(ore), family, *lines), [(30, ore[0], 'bedrock')])

    def test_a_block_that_grows_back(self):
        self.assertEqual(self.changes(self.terrain(('packed_ice',)), 'glacite', (130, 'air'), (170, 'packed_ice')),
                         [(30, 'packed_ice', 'air'), (70, 'air', 'packed_ice')])

    def test_mithril_that_turns_to_titanium_stays(self):
        self.assertEqual(self.changes(self.terrain(('prismarine',)), 'mithril', (130, 'polished_diorite')), [(30, 'prismarine', 'polished_diorite')])

    def test_a_hole_in_the_cached_terrain_was_ore_at_the_start(self):
        for cached in ('bedrock', 'air'):
            with self.subTest(cached=cached):
                terrain = self.terrain(('packed_ice',))
                terrain.decoded[(0, 4, 0)][1 << 8 | 3 << 4] = terrain.state(cached)
                self.assertEqual(self.changes(terrain, 'glacite', (130, 'air')), [(0, cached, 'packed_ice'), (30, 'packed_ice', 'air')])

    def test_the_blocks_behind_the_hole_are_in_the_page(self):
        terrain = self.terrain(('packed_ice',))
        self.changes(terrain, 'glacite', (130, 'air'))
        cells = replay.visible_blocks(self.run, terrain, self.found, 8)
        for behind in ((0, 65, 4), (0, 64, 3), (0, 66, 3), (1, 65, 3)):
            self.assertNotIn(cells.get(behind, terrain.HIDDEN), (terrain.HIDDEN, terrain.AIR), behind)
        # Rock behind ore that still stands stays out.
        self.assertNotIn((4, 67, 4), cells)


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
