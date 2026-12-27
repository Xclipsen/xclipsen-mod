package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The camera comes first: a walk begins once it looks where it goes, and a corner shows in the view before the feet are there. */
class WalkLookTest {
	/** Degrees between the view and where a tick took the feet on the ground, 0 while they hardly move. */
	private class Aside(private val body: WalkBody) {
		private var x = body.x
		private var z = body.z
		private var stretch = 0
		/** The most ticks in a row more than 45 degrees off. */
		var longest = 0

		fun tick() {
			val dx = body.x - x
			val dz = body.z - z
			x = body.x
			z = body.z
			val off = if (body.onGround && hypot(dx, dz) >= 0.1) abs(Mth.wrapDegrees(EtherwarpRays.yawOf(dx, dz) - body.yaw)) else 0.0f
			stretch = if (off > 45.5f) stretch + 1 else 0
			longest = maxOf(longest, stretch)
		}
	}

	@Test
	fun `from standing the turn comes first, then the forward key, then the sprint`() {
		val starts = HashSet<Int>()
		for (speed in listOf(0.1, 0.4)) for (off in listOf(60, 90, 135, 180, -90, -135)) for (seed in 1L..5L) {
			val grid = WalkGrid.floor()
			val body = WalkBody(grid, 0.5, 100.0, 0.5, speed)
			// The way goes east, which is yaw -90.
			body.yaw = -90.0f + off
			val aside = Aside(body)
			var first = 0
			var view = 0.0
			val outcome = assertNotNull(
				walk(grid, body, cell(25, 100, 0), random = java.util.Random(seed)) { tick, keys ->
					aside.tick()
					if (keys.forward == 0 && keys.left == 0) return@walk
					if (first == 0) {
						first = tick
						view = keys.aside
						assertEquals(1 to 0, keys.forward to keys.left, "speed $speed, $off off: the first key")
					}
					assertTrue(keys.forward > 0 || tick > first + 10, "speed $speed, $off off, tick $tick: ${keys.forward}/${keys.left}")
					assertTrue(!keys.sprint || keys.aside < 45.0, "speed $speed, $off off: sprints ${keys.aside} off the way")
				},
			)
			assertTrue(outcome.arrived, "speed $speed, $off off: ${outcome.at}")
			assertTrue(view < 42.5, "speed $speed, $off off: sets off $view off the way")
			assertTrue(first in 2..12, "speed $speed, $off off: first step after $first")
			assertTrue(aside.longest <= 3, "speed $speed, $off off: ${aside.longest} ticks where it does not look")
			starts += first
		}
		assertTrue(starts.size > 2, "$starts")
	}

	@Test
	fun `a bend right behind the first step is looked at before that step`() {
		// Walls: one block west, three north, then back east.
		val grid = WalkGrid.floor(z1 = 40).box(-20, 100, -20, 40, 102, 40).carve(-1, 100, 0, 0, 102, 0).carve(-1, 100, -3, -1, 102, 0).carve(-1, 100, -3, 25, 102, -3)
		// 2.5 blocks on the way is one to the west and 1.5 to the north.
		val bend = EtherwarpRays.yawOf(-1.0, -1.5)
		for (speed in listOf(0.1, 0.4)) for (yaw in listOf(0.0f, 20.0f, 60.0f, 90.0f, -120.0f)) for (seed in 1L..5L) {
			val body = WalkBody(grid, 0.5, 100.0, 0.5, speed)
			body.yaw = yaw
			var first = 0
			var off = 0.0f
			val outcome = assertNotNull(
				walk(grid, body, cell(18, 100, -3), random = java.util.Random(seed)) { tick, keys ->
					if (first == 0 && (keys.forward != 0 || keys.left != 0)) {
						first = tick
						off = abs(Mth.wrapDegrees(bend - body.yaw))
					}
				},
			)
			assertTrue(outcome.arrived, "speed $speed, from $yaw: ${outcome.at}")
			assertTrue(off < 55.0f, "speed $speed, from $yaw: sets off $off off the bend")
			assertTrue(first in 2..14, "speed $speed, from $yaw: first step after $first")
		}
	}

	@Test
	fun `a camera at rest holds nobody up`() {
		val grid = WalkGrid.floor()
		val way = WalkFollower(grid, assertNotNull(path(grid, cell(0, 100, 0), cell(10, 100, 0))))
		val steering = WalkSteering(grid)
		val body = WalkSteering.Body()
		body.x = 0.5
		body.y = 100.0
		body.z = 0.5
		body.targetYaw = 0.0f
		steering.update(way.update(body.x, body.y, body.z, 0.0, 0.0, true), body)
		assertEquals(0 to 1, steering.forward to steering.left, "the way is on the left of a view that stays")
		body.targetYaw = -90.0f
		steering.update(way.update(body.x, body.y, body.z, 0.0, 0.0, true), body)
		assertEquals(0 to 0, steering.forward to steering.left, "the view is about to turn there")
		// Backing off is no way: at once, whatever the camera does.
		steering.update(WalkFollower.Steer().apply { targetX = 0.5; targetZ = -5.0 }, body)
		assertEquals(-1 to 0, steering.forward to steering.left)
	}

	@Test
	fun `a jump keeps its keys on the way up`() {
		val grid = WalkGrid.floor()
		val way = WalkFollower(grid, assertNotNull(path(grid, cell(0, 100, 0), cell(10, 100, 0))))
		val body = WalkSteering.Body()
		body.x = 0.5
		body.y = 100.4
		body.z = 0.5
		body.yaw = 0.0f
		body.targetYaw = -90.0f
		body.onGround = false
		// Stopped by the side of the block it jumps onto: no speed left and nothing fallen yet.
		body.vy = 0.3
		val rising = WalkSteering(grid)
		rising.update(way.update(body.x, body.y, body.z, 0.0, 0.0, false), body)
		assertFalse(rising.waits)
		assertEquals(0 to 1, rising.forward to rising.left)
		// Set down by a warp from a hair above the ground, the view comes first.
		body.y = 100.05
		body.vy = -0.08
		val landing = WalkSteering(grid)
		landing.update(way.update(body.x, body.y, body.z, 0.0, 0.0, false), body)
		assertTrue(landing.waits)
	}

	@Test
	fun `a step back onto the way leaves the view on it`() {
		// A plank along x, the feet more than half over its side: they go back to its middle first, a right angle off the way.
		val plank = WalkGrid(0).box(-2, 99, 0, 12, 99, 0)
		val hanging = WalkFollower(plank, assertNotNull(path(plank, cell(0, 100, 0), cell(10, 100, 0))))
		val back = hanging.update(0.5, 100.0, 1.2, 0.0, 0.0, true)
		assertEquals(0.5 to 0.5, back.targetX to back.targetZ)
		assertTrue(viewOff(back, 0.5, 1.2) < 30.0f, "looks ${back.lookX}, ${back.lookZ}")
		// Beside the start of a jump along x: back to it first, which lies behind.
		val gap = WalkGrid(0).box(-2, 99, -1, 0, 99, 1).box(1, 100, 0, 12, 100, 0)
		val jumping = WalkFollower(gap, assertNotNull(path(gap, cell(0, 100, 0), cell(10, 101, 0))))
		val start = jumping.update(0.7, 100.0, 1.2, 0.0, 0.0, true)
		assertEquals(0.5 to 0.5, start.targetX to start.targetZ)
		assertTrue(viewOff(start, 0.7, 1.2) < 45.0f, "looks ${start.lookX}, ${start.lookZ}")
	}

	/** Degrees between the view of [steer] from ([x], [z]) and east. */
	private fun viewOff(steer: WalkFollower.Steer, x: Double, z: Double): Float =
		abs(Mth.wrapDegrees(EtherwarpRays.yawOf(steer.lookX - x, steer.lookZ - z) + 90.0f))

	@Test
	fun `before a corner the view leads around it`() {
		// Two wide corridors with a right angle at x 20..21.
		val grid = WalkGrid.floor(z1 = 40).box(-20, 100, -20, 40, 102, 40).carve(0, 100, 0, 21, 102, 1).carve(20, 100, 0, 21, 102, 30)
		for (speed in listOf(0.1, 0.2, 0.4)) for (seed in 1L..5L) {
			val body = WalkBody(grid, 0.5, 100.0, 0.5, speed)
			body.yaw = -90.0f
			val aside = Aside(body)
			var turned = 0.0f
			val outcome = assertNotNull(
				walk(grid, body, cell(20, 100, 28), random = java.util.Random(seed)) { _, _ ->
					aside.tick()
					if (body.x < 19.5) turned = maxOf(turned, abs(Mth.wrapDegrees(body.yaw + 90.0f)))
				},
			)
			assertTrue(outcome.arrived, "speed $speed: ${outcome.at}")
			assertTrue(aside.longest <= 3, "speed $speed: ${aside.longest} ticks where it does not look")
			if (speed > 0.3) assertTrue(turned > 10.0f, "speed $speed: only $turned degrees before the corner")
		}
	}

	@Test
	fun `the view rests between two corners and turns once at each`() {
		// East, south and east again through corridors three blocks wide.
		val grid = WalkGrid.floor(x1 = 60, z1 = 40).box(-20, 100, -20, 60, 102, 40).carve(0, 100, 0, 22, 102, 2).carve(20, 100, 0, 22, 102, 24).carve(20, 100, 22, 46, 102, 24)
		for (speed in listOf(0.1, 0.2, 0.4)) for (seed in 1L..5L) {
			val body = WalkBody(grid, 0.5, 100.0, 1.5, speed)
			body.yaw = -90.0f
			var before = body.yaw
			var turned = 0.0
			var rested = 0
			val outcome = assertNotNull(
				walk(grid, body, cell(45, 100, 23), random = java.util.Random(seed)) { _, _ ->
					val turn = abs(body.yaw - before)
					before = body.yaw
					turned += turn
					if (turn < 0.5f) rested++
				},
			)
			assertTrue(outcome.arrived, "speed $speed: ${outcome.at}")
			assertTrue(turned < 220.0, "speed $speed: turned $turned degrees for two right angles")
			assertTrue(rested > outcome.ticks * 0.4, "speed $speed: rested $rested of ${outcome.ticks} ticks")
		}
	}

	private fun path(grid: WalkGrid, from: Long, to: Long): WalkPath? {
		val search = WalkSearch(grid, from, to)
		search.runAll()
		return search.partialPath()?.let { WalkPath.smooth(grid, it) }
	}
}
