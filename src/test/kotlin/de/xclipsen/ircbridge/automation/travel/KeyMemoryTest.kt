package de.xclipsen.ircbridge.automation.travel

import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The keys of [WalkSteering] remember those of the tick before: none goes up or down for a tick only. */
class KeyMemoryTest {
	private val grid = WalkGrid.floor()
	private val body = WalkSteering.Body().apply { x = 0.5; y = 100.0; z = 0.5 }

	/** A way [off] degrees to the right of a view to the south (yaw 0), without a path. */
	private fun way(off: Double, sprint: Boolean = true) = WalkFollower.Steer().apply {
		targetX = body.x - 5.0 * sin(Math.toRadians(off))
		targetZ = body.z + 5.0 * cos(Math.toRadians(off))
		this.sprint = sprint
	}

	private fun WalkSteering.keys(off: Double): Pair<Int, Int> {
		update(way(off), body)
		return forward to left
	}

	@Test
	fun `a way between two directions of the keys does not make the side key flicker`() {
		assertEquals(1 to 0, WalkSteering(grid).keys(20.0))
		assertEquals(1 to -1, WalkSteering(grid).keys(25.0), "from no keys the nearest direction")
		val steering = WalkSteering(grid)
		for (off in listOf(0.0, 25.0, 20.0, 25.5)) assertEquals(1 to 0, steering.keys(off), "$off off")
		assertEquals(1 to -1, steering.keys(27.0), "too far aside")
		for (off in listOf(20.0, 25.0, 19.5)) assertEquals(1 to -1, steering.keys(off), "$off off, with the side key down")
		assertEquals(1 to 0, steering.keys(10.0))
	}

	@Test
	fun `keys that lead into a wall or off the ground are not kept`() {
		// The wall begins at x 1, on the left of the view; the way goes 20 degrees to the left, W and A 45.
		val walled = WalkSteering(WalkGrid.floor().box(1, 100, -5, 1, 101, 5))
		assertEquals(1 to 1, walled.keys(-40.0))
		body.x = 0.7
		assertEquals(1 to 0, walled.keys(-20.0))
		// The ground ends at x 0, on the right of the view.
		body.x = 3.0
		val ledge = WalkSteering(WalkGrid(0).box(0, 99, -5, 10, 99, 20))
		assertEquals(1 to -1, ledge.keys(40.0))
		body.x = -0.2
		assertEquals(1 to 0, ledge.keys(20.0))
	}

	@Test
	fun `the sprint key stays down as long as the forward key`() {
		val steering = WalkSteering(grid)
		steering.update(way(0.0), body)
		assertTrue(steering.sprint)
		// Vanilla sprints on, whether the way asks for it in this tick or not.
		steering.update(way(0.0, sprint = false), body)
		assertTrue(steering.sprint)
		steering.update(way(0.0), body, release = true)
		assertFalse(steering.sprint)
		steering.update(way(0.0, sprint = false), body)
		assertFalse(steering.sprint, "a new start asks the way again")
	}

	@Test
	fun `out of the water the keys of the swim count, not those from before it`() {
		val steering = WalkSteering(grid)
		assertEquals(1 to -1, steering.keys(27.0))
		steering.takeOver(forward = 1)
		assertEquals(1 to 0, steering.keys(25.0))
	}

	@Test
	fun `out of a stall the walk goes on from the keys of the step or from none`() {
		val steering = WalkSteering(grid)
		assertEquals(1 to -1, steering.keys(27.0))
		// A step aside ends with the side key down, which leads 25 degrees past the way.
		steering.takeOver(forward = 1, left = -1)
		assertEquals(1 to -1, steering.keys(20.0))
		steering.takeOver(0)
		assertEquals(1 to 0, steering.keys(20.0))
	}
}
