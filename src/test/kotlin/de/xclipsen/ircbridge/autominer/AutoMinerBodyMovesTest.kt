package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.automation.travel.WalkGrid
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The miner's body moves: a short step or sneak tap every 8 to 15 seconds, now and then a double tap. */
class AutoMinerBodyMovesTest {
	@Test
	fun `a move comes every 8 to 15 seconds and waits while the player acts`() {
		val moves = AutoMinerBodyMoves(Random(3L))
		var tick = 500L
		moves.reset(tick)
		var last = tick
		var count = 0
		while (count < 100) {
			tick++
			if (!moves.due(tick)) continue
			assertTrue(tick - last in AutoMinerBodyMoves.MIN_GAP_TICKS..AutoMinerBodyMoves.MAX_GAP_TICKS, "gap ${tick - last}")
			last = tick
			moves.moved(tick)
			count++
		}
		moves.postpone(tick)
		assertFalse(moves.due(tick + AutoMinerBodyMoves.RETRY_MIN_TICKS - 1), "a postponed move waits")
		assertTrue(moves.due(tick + AutoMinerBodyMoves.RETRY_MAX_TICKS), "and then comes")
	}

	@Test
	fun `taps are short, sometimes doubled`() {
		val moves = AutoMinerBodyMoves(Random(5L))
		var doubles = 0
		repeat(5000) {
			assertTrue(moves.tapTicks() in AutoMinerBodyMoves.TAP_MIN_TICKS..AutoMinerBodyMoves.TAP_MAX_TICKS)
			assertTrue(moves.tapGapTicks() in AutoMinerBodyMoves.TAP_GAP_MIN_TICKS..AutoMinerBodyMoves.TAP_GAP_MAX_TICKS)
			if (moves.doubleTap()) doubles++
		}
		assertTrue(doubles in 1250..1750, "about three taps in ten are double ($doubles of 5000)")
	}

	@Test
	fun `steps are 0_1 to 0_3 s, on ice only one or two ticks`() {
		val moves = AutoMinerBodyMoves(Random(7L))
		repeat(2000) {
			assertTrue(moves.stepTicks(slippery = false) in 2..6)
			assertTrue(moves.stepTicks(slippery = true) in 1..2)
		}
	}

	@Test
	fun `a fast player sneaks while stepping, so no step goes farther than a vanilla one`() {
		val moves = AutoMinerBodyMoves(Random(9L))
		val sneakedTicks = HashSet<Int>()
		repeat(2000) {
			// Vanilla speed: never sneaked, the full 2 to 6 ticks.
			val normal = moves.stepPlan(slippery = false, speed = 0.1, sneakSpeed = 0.3, friction = 0.6)
			assertFalse(normal.sneak)
			assertTrue(normal.ticks in 2..6)
			// Speed 400 (attribute 0.4): two unsneaked ticks would carry 1.7 blocks, so it sneaks: 2 to 5 ticks, 0.5 to 1.3 blocks.
			val fast = moves.stepPlan(slippery = false, speed = 0.4, sneakSpeed = 0.3, friction = 0.6)
			assertTrue(fast.sneak)
			sneakedTicks += fast.ticks
			assertTrue(fast.distance in 0.5..AutoMinerBodyMoves.MAX_STEP_DISTANCE, "sneaked step ${fast.ticks}t ${fast.distance}")
			assertEquals(AutoMinerBodyMoves.stepDistance(fast.ticks, 0.4 * 0.3, 0.6), fast.distance, 1.0E-9)
			// On ice one or two ticks: one glides 0.83 blocks unsneaked, two (1.66) are sneaked (0.5).
			val ice = moves.stepPlan(slippery = true, speed = 0.4, sneakSpeed = 0.3, friction = 0.98)
			assertTrue(ice.ticks in 1..2 && ice.distance <= AutoMinerBodyMoves.MAX_STEP_DISTANCE)
			assertEquals(ice.ticks == 2, ice.sneak)
		}
		assertEquals(setOf(2, 3, 4, 5), sneakedTicks)
	}

	@Test
	fun `a step out from under a block takes the longest tap the speed allows`() {
		val moves = AutoMinerBodyMoves(Random(13L))
		repeat(50) {
			// Vanilla speed: the full 6 ticks, 1.3 blocks with the coast.
			val normal = moves.stepPlan(slippery = false, speed = 0.1, sneakSpeed = 0.3, friction = 0.6, longest = true)
			assertEquals(AutoMinerBodyMoves.STEP_MAX_TICKS, normal.ticks)
			assertFalse(normal.sneak)
			// Fast: sneaked and shortened to the longest tap within a vanilla step, as any step.
			val fast = moves.stepPlan(slippery = false, speed = 0.4, sneakSpeed = 0.3, friction = 0.6, longest = true)
			assertTrue(fast.sneak)
			assertEquals(5, fast.ticks)
			// On ice two ticks (sneaked at this speed).
			assertEquals(2, moves.stepPlan(slippery = true, speed = 0.4, sneakSpeed = 0.3, friction = 0.98, longest = true).ticks)
		}
	}

	@Test
	fun `a step that swings the aim far is measured in degrees`() {
		// Aim point 2.5 blocks ahead (+z): a 0.5-block step sideways turns it by about 11 degrees, one along the line by none.
		assertEquals(11.3, AutoMinerBodyMoves.aimTurn(0.0, 1.62, 0.0, 0.0, 1.62, 2.5, 0.5, 0.0), 0.1)
		assertEquals(0.0, AutoMinerBodyMoves.aimTurn(0.0, 1.62, 0.0, 0.0, 1.62, 2.5, 0.0, -0.8), 1.0E-6)
		assertTrue(AutoMinerBodyMoves.aimTurn(0.0, 1.62, 0.0, 0.0, 1.62, 2.5, 0.86, 0.0) > AutoMinerBodyMoves.MAX_AIM_TURN)
	}

	@Test
	fun `step keys move the player like vanilla's input rotation`() {
		// Yaw 0 faces south (+z); left of that is east (+x).
		assertVector(0.0, 1.0, AutoMinerBodyMoves.stepVector(AutoMinerBodyMoves.FORWARD, 0f))
		assertVector(0.0, -1.0, AutoMinerBodyMoves.stepVector(AutoMinerBodyMoves.BACK, 0f))
		assertVector(1.0, 0.0, AutoMinerBodyMoves.stepVector(AutoMinerBodyMoves.LEFT, 0f))
		assertVector(-1.0, 0.0, AutoMinerBodyMoves.stepVector(AutoMinerBodyMoves.RIGHT, 0f))
		// Yaw 90 faces west (-x); left of that is south (+z).
		assertVector(-1.0, 0.0, AutoMinerBodyMoves.stepVector(AutoMinerBodyMoves.FORWARD, 90f))
		assertVector(0.0, 1.0, AutoMinerBodyMoves.stepVector(AutoMinerBodyMoves.LEFT, 90f))
	}

	@Test
	fun `a step travels about as far as vanilla walks, coast included`() {
		assertEquals(0.43, AutoMinerBodyMoves.stepDistance(2, 0.1, 0.6), 0.01)
		assertEquals(1.30, AutoMinerBodyMoves.stepDistance(6, 0.1, 0.6), 0.01)
		// Packed ice: slow to start, but the glide carries a two-tick tap as far as one on stone.
		assertEquals(0.21, AutoMinerBodyMoves.stepDistance(1, 0.1, 0.98), 0.01)
		assertEquals(0.42, AutoMinerBodyMoves.stepDistance(2, 0.1, 0.98), 0.01)
		assertTrue(AutoMinerBodyMoves.stepDistance(6, 0.1, 0.98) > 1.0, "a long tap on ice glides for more than a block")
	}

	@Test
	fun `steps head back to the spot and never wander off`() {
		val moves = AutoMinerBodyMoves(Random(11L))
		// At the spot: every key, in a random order.
		val firsts = IntArray(4)
		repeat(4000) {
			val order = moves.stepOrder(0.0, 0.0, 0f, 1.0)
			assertEquals(4, order.size)
			firsts[order[0]]++
		}
		assertTrue(firsts.all { it in 800..1200 }, "every key comes first about as often (${firsts.toList()})")
		// One block east of the spot, facing south: right (west) heads back, mostly first.
		var back = 0
		repeat(4000) {
			if (moves.stepOrder(1.0, 0.0, 0f, 0.5)[0] == AutoMinerBodyMoves.RIGHT) back++
		}
		assertTrue(back in 3400..3700, "the step back comes first in about 85 % ($back of 4000)")
		// 1.5 east: a 1-block step further east would end 2.5 from the spot, so left is left out.
		repeat(200) {
			val order = moves.stepOrder(1.5, 0.0, 0f, 1.0)
			assertFalse(AutoMinerBodyMoves.LEFT in order)
			assertTrue(AutoMinerBodyMoves.FORWARD in order && AutoMinerBodyMoves.RIGHT in order)
		}
	}

	@Test
	fun `a step needs level, safe ground along its line`() {
		val east = AutoMinerBodyMoves.stepVector(AutoMinerBodyMoves.LEFT, 0f)
		fun clear(grid: WalkGrid, distance: Double = 1.3): Boolean =
			AutoMinerBodyMoves.stepClear(grid, 0.5, 0.5, 100, 100.0, east[0], east[1], distance)
		assertTrue(clear(WalkGrid.floor()), "open floor")
		// Along a wall: fine.
		assertTrue(clear(WalkGrid.floor().box(-2, 100, -1, 4, 101, -1)), "along a wall")
		// A hole, water or a wall on the line (the stop plus its margin reaches column 2).
		assertFalse(clear(WalkGrid.floor().clear(2, 99, 0)), "a hole ahead")
		assertFalse(clear(WalkGrid.floor().set(2, 100, 0, WalkGrid.WATER)), "water ahead")
		assertFalse(clear(WalkGrid.floor().set(2, 100, 0)), "a wall ahead")
		// A hole two columns on: a long step would end beside it (an edge), a short one stops a column before.
		assertFalse(clear(WalkGrid.floor().clear(3, 99, 0)), "a long step towards a hole")
		assertTrue(clear(WalkGrid.floor().clear(3, 99, 0), distance = 0.4), "a short step stops short of the hole")
		// Lava or an edge next to the line.
		assertFalse(clear(WalkGrid.floor().set(1, 100, 1, WalkGrid.LAVA)), "lava beside the line")
		assertFalse(clear(WalkGrid.floor().clear(1, 99, 1)), "a drop beside the line")
		// Up a slab is no step.
		assertFalse(clear(WalkGrid.floor().set(1, 100, 0, WalkGrid.SLAB)), "a slab ahead")
	}

	private fun assertVector(x: Double, z: Double, actual: DoubleArray) {
		assertTrue(abs(actual[0] - x) < 1.0E-9 && abs(actual[1] - z) < 1.0E-9, "expected ($x, $z), got (${actual[0]}, ${actual[1]})")
	}
}
