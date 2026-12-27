package de.xclipsen.ircbridge.autominer.vein

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SneakStrideTest {
	private val stride = SneakStride(Random(3L))

	/** Lengths of the bursts and the pauses between them over [ticks] ticks. */
	private fun lengths(ticks: Int, ahead: (Boolean) -> Double, inReach: Int = 20, behind: Int = 0): Pair<List<Int>, List<Int>> {
		val bursts = ArrayList<Int>()
		val pauses = ArrayList<Int>()
		var length = 0
		var going = false
		repeat(ticks) {
			val now = stride.tick(ahead(going), inReach, behind, room = 50.0)
			if (now == going) {
				length++
			} else {
				(if (going) bursts else pauses).add(length)
				length = 1
				going = now
			}
		}
		return bursts to pauses.drop(1)
	}

	@Test
	fun `short bursts with a pause between them while the crosshair keeps ahead`() {
		val (bursts, pauses) = lengths(4000, { 2.5 })
		assertTrue(bursts.size > 80, "${bursts.size} bursts")
		assertTrue(bursts.all { it in 8..17 }, "$bursts")
		assertTrue(pauses.all { it in 8..35 }, "$pauses")
	}

	@Test
	fun `feet that caught up let go, but no key is tapped shorter than four ticks`() {
		val (bursts, _) = lengths(4000, { going -> if (going) -3.0 else 2.5 })
		assertTrue(bursts.isNotEmpty() && bursts.all { it in 4..12 }, "$bursts")
	}

	@Test
	fun `the feet stand while the crosshair is behind them or ore would be left behind, but not forever`() {
		for (pauses in listOf(lengths(4000, { -1.0 }).second, lengths(4000, { 2.5 }, inReach = 8, behind = 5).second)) {
			assertTrue(pauses.size > 40 && pauses.all { it in 43..71 }, "$pauses")
		}
		assertTrue(lengths(400, { 2.5 }, inReach = 20, behind = 9).first.isNotEmpty(), "what stays behind is no loss with this much ahead")
	}

	@Test
	fun `with the crosshair just before them they stand longer, but not forever`() {
		val near = lengths(4000, { going -> if (going) -2.0 else 0.4 }).second
		val far = lengths(4000, { going -> if (going) -2.0 else 3.0 }).second
		assertTrue(near.average() > far.average() + 5.0 && near.max() <= 70, "$near $far")
	}

	@Test
	fun `little ore in reach hurries them on`() {
		val (bursts, pauses) = lengths(2000, { 0.0 }, inReach = 2, behind = 9)
		assertTrue(bursts.size > 80 && pauses.all { it in 4..7 }, "$bursts $pauses")
	}

	@Test
	fun `no burst without room`() {
		repeat(200) { assertFalse(stride.tick(3.0, 1, 0, room = 0.3)) }
	}

	@Test
	fun `the keys follow from the look`() {
		// Yaw 0 looks along +z, left of it is +x.
		for ((way, keys) in listOf((0.0 to 1.0) to (1 to 0), (1.0 to 0.0) to (0 to 1), (-1.0 to 0.0) to (0 to -1), (1.0 to 1.0) to (1 to 1), (-1.0 to 1.0) to (1 to -1))) {
			val fresh = SneakStride(Random(1L))
			assertTrue(fresh.steer(0.0f, way.first, way.second))
			assertEquals(keys, fresh.forward to fresh.left, "$way")
		}
		assertFalse(stride.steer(0.0f, 0.0, -1.0), "never backwards")
		assertEquals(0 to 0, stride.forward to stride.left)
	}

	@Test
	fun `a pair stays down until it is clearly wrong for a while`() {
		stride.tick(3.0, 1, 0, 9.0)
		assertTrue(stride.steer(0.0f, 0.0, 1.0))
		stride.steer(30.0f, 0.0, 1.0)
		assertEquals(1 to 0, stride.forward to stride.left, "30 degrees off is no reason to change")
		repeat(2) { stride.steer(-60.0f, 0.0, 1.0) }
		assertEquals(1 to 0, stride.forward to stride.left)
		stride.steer(-60.0f, 0.0, 1.0)
		assertEquals(1, stride.forward, "the old key overlaps the new one")
		assertTrue(stride.left != 0)
		val exact = SneakStride(Random(1L))
		exact.steer(0.0f, 0.0, 1.0)
		exact.steer(-90.0f, 0.0, 1.0, exact = true)
		assertEquals(0, exact.forward, "at a step at once")
	}
}
