package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.travel.WalkGrid.Companion.cell
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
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
			var view = 0.0f
			val outcome = assertNotNull(
				walk(grid, body, cell(25, 100, 0), random = java.util.Random(seed)) { tick, keys ->
					aside.tick()
					val left = abs(Mth.wrapDegrees(body.yaw + 90.0f))
					if (keys.forward == 0 && keys.left == 0) return@walk
					if (first == 0) {
						first = tick
						view = left
						assertEquals(1 to 0, keys.forward to keys.left, "speed $speed, $off off: the first key")
					}
					assertTrue(keys.forward > 0 || tick > first + 10, "speed $speed, $off off, tick $tick: ${keys.forward}/${keys.left}")
					assertTrue(!keys.sprint || left < 45.0f, "speed $speed, $off off: sprints $left off the way")
				},
			)
			assertTrue(outcome.arrived, "speed $speed, $off off: ${outcome.at}")
			// The key is chosen for the view of the tick it is read in, a little further round.
			assertTrue(view < 75.0f, "speed $speed, $off off: sets off $view off the way")
			assertTrue(first in 2..12, "speed $speed, $off off: first step after $first")
			assertTrue(aside.longest <= 3, "speed $speed, $off off: ${aside.longest} ticks where it does not look")
			starts += first
		}
		assertTrue(starts.size > 3, "$starts")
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

	private fun path(grid: WalkGrid, from: Long, to: Long): WalkPath? {
		val search = WalkSearch(grid, from, to)
		search.runAll()
		return search.partialPath()?.let { WalkPath.smooth(grid, it) }
	}
}
