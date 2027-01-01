package de.xclipsen.ircbridge

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteProgressTest {
	/** A route along a line; the player stands at a position on it. */
	private class Line(vararg val points: Double, val reach: Double = 2.0, val skipping: Boolean = false, val backwards: Boolean = true, val etherwarp: Int = -1) {
		val route = IntArray(points.size) { it }
		val progress = RouteProgress(points.size)
		var current = 0

		fun stand(at: Double, ticks: Int = 1): Int {
			repeat(ticks) {
				for (index in points.indices) {
					val distance = abs(points[index] - at)
					progress.distances[index] = if (distance < reach) distance else RouteProgress.OUT_OF_REACH
				}
				val next = progress.advance(route, current, etherwarp, skipping, backwards)
				if (next >= 0) current = next
			}
			return current
		}

		fun set(index: Int) {
			current = index
			progress.hold()
		}
	}

	@Test
	fun `a route goes on from point to point and starts over after the last one`() {
		val line = Line(0.0, 10.0, 20.0)
		assertEquals(listOf(0, 1, 2, 0), listOf(0.0, 10.0, 20.0, 0.0).map { line.stand(it, ticks = 3) })
	}

	@Test
	fun `within reach of two points the route does not jump between them`() {
		val line = Line(0.0, 1.5, 10.0)
		assertEquals(1, line.stand(1.0))
		repeat(20) { assertEquals(1, line.stand(1.0)) }
		val pair = Line(0.0, 1.5)
		pair.stand(1.0)
		repeat(20) { assertEquals(1, pair.stand(1.0)) }
	}

	@Test
	fun `points close together all count while walking, forwards and back`() {
		val line = Line(0.0, 1.5, 3.0, 4.5, 20.0)
		for (step in 0..45) line.stand(step / 10.0)
		assertEquals(3, line.current)
		for (step in 45 downTo 0) line.stand(step / 10.0)
		assertEquals(0, line.current)
	}

	@Test
	fun `a route moved by hand stays there`() {
		val line = Line(0.0, 10.0, 20.0)
		line.stand(0.0)
		line.stand(10.0)
		line.set(2)
		assertEquals(2, line.stand(10.0, ticks = 5), "next while standing on the point before")
		line.stand(20.0)
		line.set(0)
		assertEquals(0, line.stand(20.0, ticks = 5), "reset on the last point")
		assertEquals(1, line.stand(10.0))
	}

	@Test
	fun `after a hand move to a point close to the next one the route still goes on`() {
		val line = Line(0.0, 1.5, 10.0)
		line.stand(0.5)
		line.set(0)
		assertEquals(0, line.stand(0.5, ticks = 3))
		for (step in 5..30) line.stand(step / 10.0)
		assertEquals(1, line.current)
	}

	@Test
	fun `going back and skipping follow their switches`() {
		val line = Line(0.0, 10.0, 20.0, 30.0)
		line.stand(10.0)
		assertEquals(0, line.stand(0.0))
		assertEquals(0, line.stand(20.0), "skipping is off")
		val skipping = Line(0.0, 10.0, 20.0, 30.0, skipping = true, backwards = false)
		assertEquals(2, skipping.stand(20.0))
		assertEquals(2, skipping.stand(10.0), "going back is off")
	}

	@Test
	fun `an etherwarp past walk points does not go back to them`() {
		val line = Line(0.0, 9.0, 10.0, 30.0, etherwarp = 2)
		line.stand(0.0)
		line.stand(11.0)
		assertEquals(2, line.stand(10.0, ticks = 5))
	}

	@Test
	fun `a landing counts when a walk point next to it was ticked off first`() {
		val route = intArrayOf(0, 1, 2, 3)
		assertTrue(RouteProgress.isBetween(route, from = 0, index = 1, to = 2))
		assertFalse(RouteProgress.isBetween(route, from = 0, index = 3, to = 2))
		assertFalse(RouteProgress.isBetween(route, from = 0, index = 2, to = 2))
		assertTrue(RouteProgress.isBetween(route, from = 3, index = 0, to = 1))
	}

	@Test
	fun `a chat coordinate is the block it lies in`() {
		assertEquals(-11, chatCoordinateBlock("-10.4"))
		assertEquals(-10, chatCoordinateBlock("-10"))
		assertEquals(72, chatCoordinateBlock("72."))
		assertNull(chatCoordinateBlock("99999999999"))
		assertNull(chatCoordinateBlock(null))
	}
}
