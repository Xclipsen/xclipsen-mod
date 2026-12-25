#!/usr/bin/env python3
"""Tests of scripts/path-report.py on made-up logs: python3 -I tools/miner-replay/test_path_report.py"""
import importlib.util
import math
import os
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'scripts', 'path-report.py')
_spec = importlib.util.spec_from_file_location('path_report', SCRIPT)
report = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(report)


class Hand:
    """Writes a recording like PathRecording.kt does, one tick at a time."""

    def __init__(self, name='walk', tick=100, speed=330):
        self.tick, self.x, self.y, self.z = tick, 0.5, 64.0, 0.5
        self.yaw, self.pitch = 0.0, 10.0
        self.lines = []
        self.event(f"RECORD v1 name={name} mod=1.6.0-dev.1 island=HUB area='Hub'")
        self.event(f'ATTR speed={speed} step=1.20 gravity=0.080 jump=0.42 boost=0 safeFall=3.0 fallDamage=1.00')

    def event(self, text, ahead=0):
        self.lines.append(f'20:00:00.000 [PTDBG t={self.tick + ahead}] {text}')

    def click(self, text):
        """A warp click: early in the next tick, before that one's MOVE."""
        self.event(text, ahead=1)

    def move(self, dx=0.0, dy=0.0, dz=0.0, ground=True, keys='FS', sneak=False, menu=False, turn=0.0):
        """One tick; the camera turns in two even halves."""
        self.tick += 1
        self.x, self.y, self.z = self.x + dx, self.y + dy, self.z + dz
        half = self.yaw + turn / 2
        self.yaw += turn
        self.event(f'MOVE p={self.x:.3f},{self.y:.3f},{self.z:.3f} v={dx:.3f},{dy:.3f},{dz:.3f} g={int(ground)} s={int(sneak)} r=1'
                   f'{" u=1" if menu else ""} k={keys} f=25:{half:.2f}/{self.pitch:.2f},50:{self.yaw:.2f}/{self.pitch:.2f}')

    def teleport(self, x, y, z, tail):
        distance = math.dist((self.x, self.y, self.z), (x, y, z))
        self.event(f'SERVERPOS d={distance:.2f} from={self.x:.3f},{self.y:.3f},{self.z:.3f} to={x:.3f},{y:.3f},{z:.3f} {tail}')
        self.x, self.y, self.z = x, y, z

    def end(self):
        self.event("RECORD end why='by command' ticks=1 walked=1.0 warped=0.0 teleported=0.0 warps=0 lagbacks=0 tps=19.9")
        return self.lines


class PathReportTest(unittest.TestCase):
    def path(self, lines):
        handle = tempfile.NamedTemporaryFile('w', suffix='.log', delete=False, encoding='utf-8')
        self.addCleanup(os.unlink, handle.name)
        with handle:
            handle.write('\n'.join(lines) + '\n')
        return handle.name

    def numbers(self, lines):
        walks, _ = report.load(self.path(lines), None)
        return report.measure(walks[0])

    def test_straight_run(self):
        hand = Hand()
        for _ in range(30):
            hand.move(keys='-')             # Typing the command: cut off.
        for _ in range(40):
            hand.move(dz=0.9)
        for _ in range(10):
            hand.move(dz=0.5, keys='F')
        for _ in range(30):
            hand.move(keys='-')
        numbers = self.numbers(hand.end())
        self.assertAlmostEqual(numbers['foot'], 41.0, places=3)
        self.assertAlmostEqual(numbers['seconds'], 51 / 20)
        self.assertEqual(numbers['foot_share'], 100.0)
        self.assertAlmostEqual(numbers['top_speed'], 18.0, places=3)
        self.assertEqual(numbers['stat'], 330)
        self.assertEqual(numbers['stops'], 0)
        self.assertEqual(numbers['rest'], 100.0)
        self.assertAlmostEqual(numbers['key_changes'], 2 * 20 / 50)  # - to FS, FS to F
        self.assertEqual(numbers['combos']['FS'], 40)
        self.assertEqual(numbers['pitch'], 10.0)
        self.assertEqual(numbers['corner_count'], 0)

    def test_stops_menus_and_jumps(self):
        hand = Hand()
        for _ in range(10):
            hand.move(dz=0.9)
        for _ in range(8):
            hand.move(keys='-')
        for _ in range(10):
            hand.move(dz=0.9)
        for _ in range(50):
            hand.move(keys='-', menu=True)  # The chat is open: neither a stop nor time.
        hand.move(dz=0.9, keys='FS')
        hand.move(dy=0.42, dz=0.9, ground=False, keys='FJS')
        hand.move(dy=-0.42, dz=0.9)
        numbers = self.numbers(hand.end())
        self.assertEqual(numbers['stops'], 1)
        self.assertAlmostEqual(numbers['stop_max'], 0.4)
        self.assertEqual(numbers['jumps'], 1)
        self.assertAlmostEqual(numbers['seconds'], 31 / 20)

    def test_warps(self):
        hand = Hand()
        hand.move(keys='-')
        for _ in range(5):
            hand.move(dz=0.9)
        hand.click('WARP #1 ether from=0.500,64.000,5.000 look=0.00/10.00 sneak=2 to=0.500,64.050,40.500 d=35.50 open=0 mana=1373')
        for _ in range(4):
            hand.move(dz=0.9, sneak=True)
        hand.teleport(0.5, 64.05, 40.5, 'click=4 warp=#1 off=0.00')
        for _ in range(6):
            hand.move(keys='-')
        hand.click('WARP #2 ether from=0.500,64.050,40.500 look=0.00/10.00 sneak=1 to=- d=- open=0 mana=-')
        hand.event('WARPCHAT #2 after=3 refused=1 There are blocks in the way')
        hand.click('WARP #3 instant from=0.500,64.050,40.500 look=0.00/10.00 sneak=0 to=0.500,64.000,52.500 d=12.00 open=0 mana=-')
        hand.event('WARPNONE #3 after=31')
        hand.teleport(9.5, 64.0, 40.5, 'click=- warp=- off=-')
        hand.move(dz=0.9)
        numbers = self.numbers(hand.end())
        self.assertEqual((numbers['warps'], numbers['ether'], numbers['refused'], numbers['silent']), (3, 2, 1, 1))
        self.assertEqual((numbers['delay'], numbers['on_target'], numbers['sneak']), (4, 100.0, 1.5))
        self.assertAlmostEqual(numbers['warp_blocks'], 31.9, places=1)
        self.assertEqual(numbers['teleports'], 1)
        self.assertAlmostEqual(numbers['foot'], 10 * 0.9, places=3)
        self.assertAlmostEqual(numbers['warped'], 31.9 + 9.0, places=1)
        self.assertAlmostEqual(numbers['running'], 100 / 3)
        # The first click came out of the run, the other two after standing since the landing six ticks before.
        self.assertEqual(numbers['still'], 5)
        self.assertEqual(numbers['chain'], 6)

    def test_lag_back_is_no_warp(self):
        hand = Hand()
        hand.move(keys='-')
        for _ in range(5):
            hand.move(dz=0.9)
        hand.teleport(0.5, 64.0, 3.7, 'click=- warp=- off=-')
        for _ in range(5):
            hand.move(dz=0.9)
        numbers = self.numbers(hand.end())
        self.assertEqual(numbers['lag_backs'], 1)
        self.assertEqual(numbers['warped'], 0.0)
        self.assertAlmostEqual(numbers['foot'], 9.0, places=3)

    def test_drop_with_drift_and_damage(self):
        hand = Hand()
        for _ in range(3):
            hand.move(dz=0.9)
        for _ in range(10):
            hand.move(dy=-1.0, dz=0.4, ground=False)
        hand.move(dy=-1.0, dz=0.4)
        for _ in range(4):
            hand.move(dz=0.9)
        hand.event('HURT hp=40.00>30.00 bar=1800/2400 drop=11.00 landed=5')
        for _ in range(3):
            hand.move(dz=0.9)
        hand.move(dy=-1.0, dz=0.9)  # A step down.
        numbers = self.numbers(hand.end())
        self.assertEqual(numbers['drop_count'], 1)
        drop = numbers['drops'][0]
        self.assertAlmostEqual(drop['height'], 11.0)
        self.assertAlmostEqual(drop['drift'], 4.4, places=3)
        self.assertEqual((drop['air'], drop['damage']), (11, 25.0))
        self.assertEqual(numbers['hurt_drops'], 1)

    def corner(self, early):
        """Runs 20 blocks along +z, takes a corner to -x (yaw 90) over three ticks, `early` ticks after the camera did."""
        hand = Hand()
        turns = {40 - early: 30.0, 41 - early: 30.0, 42 - early: 30.0}
        for tick in range(80):
            degrees = 0.0 if tick < 40 else min(90.0, 30.0 * (tick - 39))
            hand.move(dx=-0.5 * math.sin(math.radians(degrees)), dz=0.5 * math.cos(math.radians(degrees)), turn=turns.get(tick, 0.0))
        return self.numbers(hand.end())

    def test_corner(self):
        together = self.corner(0)
        self.assertEqual(together['corner_count'], 1)
        self.assertAlmostEqual(together['corners'][0]['degrees'], 90.0, places=1)
        self.assertEqual(together['lead'], 0)
        self.assertLess(together['cut'], 0.5)
        ahead = self.corner(4)
        self.assertEqual(ahead['lead'], 4)
        self.assertAlmostEqual(ahead['begun'] - together['begun'], 2.0, places=3)
        self.assertAlmostEqual(ahead['turn_max'], 30.0 * math.cos(math.radians(10.0)), delta=0.3)
        self.assertGreater(ahead['per_block'], 2.0)

    def test_retried_upload_and_new_recording(self):
        first = Hand('first')
        for _ in range(20):
            first.move(dz=0.9)
        lines = first.end()
        second = Hand('second', tick=400)
        for _ in range(10):
            second.move(dz=0.9)
        walks, _ = report.load(self.path(['# header'] + lines[:12] + lines[2:] + second.end()), None)
        self.assertEqual([(walk.name, len(walk.ticks)) for walk in walks], [('first', 20), ('second', 10)])
        self.assertEqual((walks[0].end, walks[0].tps), ('by command', '19.9'))
        picked, _ = report.load(self.path(lines + second.lines), 'sec')
        self.assertEqual([walk.name for walk in picked], ['second'])
        with self.assertRaises(SystemExit):
            report.load(self.path(lines), 'nope')

    def test_retried_upload_across_two_recordings(self):
        first, second = Hand('first'), Hand('second', tick=130)
        for _ in range(20):
            first.move(dz=0.9)
        for _ in range(10):
            second.move(dz=0.9)
        chunk = first.end()[-3:] + second.lines[:6]
        walks, _ = report.load(self.path(first.lines[:-3] + chunk + chunk + second.end()[6:]), None)
        self.assertEqual([(walk.name, len(walk.ticks), walk.end) for walk in walks], [('first', 20, 'by command'), ('second', 10, 'by command')])

    def test_camera_speed_between_frames(self):
        """60 fps at a steady 60 degrees/s: each tick's own sample is one frame old."""
        hand = Hand()
        lines, frame, written = hand.lines, 0, 0
        for tick in range(1, 41):
            looks = []
            while frame / 60 * 1000 + 0.7 < tick * 50:
                looks.append((round(frame / 60 * 1000 + 0.7) - written, frame))
                frame += 1
            looks.append((tick * 50 - written, frame - 1))
            written = tick * 50
            lines.append(f'[PTDBG t={100 + tick}] MOVE p=0.500,64.000,{0.5 + tick * 0.9:.3f} v=0.000,0.000,0.900 g=1 s=0 r=1 k=FS f='
                         + ','.join(f'{ms}:{yaw:.2f}/0.00' for ms, yaw in looks))
        numbers = self.numbers(hand.end())
        self.assertAlmostEqual(numbers['frame_p50'], 60.0, delta=4.0)
        self.assertLess(numbers['frame_p99'], 66.0)

    def test_area_with_an_apostrophe(self):
        hand = Hand()
        hand.lines[0] = hand.lines[0].replace("area='Hub'", "area='Jerry's Workshop'")
        for _ in range(5):
            hand.move(dz=0.9)
        walks, _ = report.load(self.path(hand.end()), None)
        self.assertEqual(walks[0].about, "Jerry's Workshop, mod 1.6.0-dev.1")

    def bot_log(self):
        lines = ['[AMDBG t=100] REPLAY v1 module=Auto Miner mod=1.6.0 speed=3000', '[AMDBG t=100] START Auto Miner at (0.50,64.00,0.50) island=X']
        z = 0.5
        for tick in range(101, 201):
            if tick == 150:
                lines.append(f'[AMDBG t={tick}] WALK WARP #1 start 0,64,{int(z) + 25} saves 20.00')
                target = int(z) + 25.5
            if tick == 152:
                lines.append(f'[AMDBG t={tick}] WALKER WARP CLICK at (0.50,64.00,{z:.2f}) onto 0,63,{int(target)} rot=0.0/5.0')
                lines.append(f'[AMDBG t={tick}] USE click of tick 152 dropped when consumed: the camera left the target')
            if tick == 155:
                lines.append(f'[AMDBG t={tick}] WALKER WARP CLICK at (0.50,64.00,{z:.2f}) onto 0,63,{int(target)} rot=0.0/5.0')
            sneak = 153 <= tick < 160
            z = target if tick == 160 else z + 0.5
            state = 'WALKING' if tick <= 190 else 'MINING'
            eye = 64.0 + (1.27 if 152 <= tick < 160 else 1.62)  # The eye drops a tick before the line says so.
            lines.append(f'[AMDBG t={tick}] CAM st={state} e=0.500,{eye:.3f},{z:.3f} g=1 s={int(sneak)} k=FS f=25:0.00/5.00,50:0.00/5.00')
        lines.append("[AMDBG t=200] STOP 'stopped by command' (user) in MINING")
        return lines

    def test_bot_run_beside_a_recording(self):
        numbers = self.numbers(self.bot_log())
        self.assertEqual(numbers['walk'].kind, 'bot')
        self.assertEqual(len(numbers['walk'].ticks), 90)
        self.assertEqual((numbers['warps'], numbers['delay'], numbers['on_target'], numbers['landed']), (1, 4, 100.0, 100.0))
        self.assertAlmostEqual(numbers['foot'], 88 * 0.5, places=3)
        self.assertAlmostEqual(numbers['foot_speed'], 10.0, places=3)
        self.assertEqual((numbers['drop_count'], numbers['lag_backs'], numbers['hurt_drops'], numbers['stat']), (0, None, None, None))
        hand = Hand('mine')
        for _ in range(60):
            hand.move(dz=0.9)
        walks, _ = report.load(self.path(hand.end()), None)
        lines = []
        report.print_table([report.measure(walks[0]), numbers], lines.append)
        text = '\n'.join(lines)
        self.assertIn('mine (hand)', text)
        self.assertIn('Auto Miner 1 (bot)', text)
        self.assertRegex(text, r'on foot while moving, blocks/s +18\.0 +10\.0')
        self.assertRegex(text, r'lag backs +0 +-')
        self.assertRegex(text, r'FS, % of ticks +100 +\d+')

    def test_status_only(self):
        walks, status = report.load(self.path(['[PTDBG t=7] STATUS speed=330, step=1.20', '[PTDBG t=90] SNEAK step=0.60, standing=1.20, changedAfter=3t']), None)
        self.assertEqual(walks, [])
        self.assertEqual(status, [(7, 'STATUS speed=330, step=1.20'), (90, 'SNEAK step=0.60, standing=1.20, changedAfter=3t')])
        with self.assertRaises(SystemExit):
            report.load(self.path(['nothing']), None)


if __name__ == '__main__':
    unittest.main()
