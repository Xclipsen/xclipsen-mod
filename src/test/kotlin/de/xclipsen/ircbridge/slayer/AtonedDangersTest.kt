package de.xclipsen.ircbridge.slayer

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AtonedDangersTest {
	/** The boss at the origin; the circle's [columns] lie one block below the feet at y 64. */
	private fun dangers(columns: Iterable<Pair<Int, Int>> = emptyList(), booms: Boolean = false) = AtonedDangers().also { dangers ->
		dangers.follow(0.0, 0.0, booms, tick = 100)
		for ((x, z) in columns) dangers.onBlock(x, 63, z, isMark = true, tick = 100)
	}

	private val disc = (-3..3).flatMap { x -> (-3..3).map { z -> x to z } }.filter { (x, z) -> x * x + z * z <= 9 }

	@Test
	fun `every corner of the body must be off the circle`() {
		val dangers = dangers(listOf(1 to 0))
		assertTrue(dangers.isOnMarks(0.9, 64.0, 0.5))
		assertFalse(dangers.isOnMarks(0.5, 64.0, 0.5))
		assertFalse(dangers.isOnMarks(0.9, 70.0, 0.5), "a floor higher up")
	}

	@Test
	fun `the ways off a circle under the feet lead over its edge, the shortest first`() {
		val dangers = dangers(disc)
		val ways = dangers.waysOff(1.5, 64.0, 0.5, tick = 101)
		assertEquals(16, ways.size)
		assertTrue(ways.first()[0] > 0.7, "the edge is nearest in the east")
		assertTrue(ways.all { (x, z) -> (1..14).any { !dangers.isOnMarks(1.5 + x * it / 2, 64.0, 0.5 + z * it / 2) } })
		assertTrue(dangers.waysOff(8.5, 64.0, 0.5, tick = 101).isEmpty())
	}

	@Test
	fun `no way off the circle leads into the lightning`() {
		val dangers = AtonedDangers()
		dangers.follow(0.0, 0.0, isBooming = true, tick = 100)
		dangers.onBlock(9, 63, 0, isMark = true, tick = 100)
		val ways = dangers.waysOff(9.5, 64.0, 0.5, tick = 101)
		assertTrue(ways.any { it[0] > 0.9 } && ways.none { it[0] < -0.9 }, "the boss is in the west")
	}

	@Test
	fun `a step onto the circle is seen, one off it is not`() {
		val dangers = dangers(listOf(3 to 0, 4 to 0))
		assertTrue(dangers.leadsOnto(1.5, 64.0, 0.5, 1.0, 0.0))
		assertFalse(dangers.leadsOnto(1.5, 64.0, 0.5, -1.0, 0.0))
		assertFalse(dangers.leadsOnto(-1.5, 64.0, 0.5, 1.0, 0.0), "far ahead")
		assertFalse(dangers.leadsOnto(3.5, 64.0, 0.5, 1.0, 0.0), "on it already: that is the way off's business")
	}

	@Test
	fun `only blocks that change near the own T5 boss count, until they change back or grow old`() {
		val dangers = AtonedDangers()
		dangers.onBlock(0, 63, 0, isMark = true, tick = 1)
		assertEquals(0, dangers.markCount, "no T5 boss")
		dangers.follow(0.0, 0.0, false, tick = 100)
		dangers.onBlock(40, 63, 0, isMark = true, tick = 100)
		assertEquals(0, dangers.markCount, "far from it")
		dangers.onBlock(0, 63, 0, isMark = true, tick = 100)
		dangers.onBlock(1, 63, 0, isMark = true, tick = 100)
		dangers.onBlock(0, 63, 0, isMark = false, tick = 120)
		assertEquals(1, dangers.markCount)
		dangers.prune(100 + AtonedDangers.MARK_TICKS + 1)
		assertEquals(0, dangers.markCount)
	}

	@Test
	fun `the lightning is to come from the first sight of the countdown on, not from the last`() {
		val dangers = AtonedDangers()
		for (tick in 100L..195L step 5) dangers.follow(3.0, 0.0, isBooming = true, tick)
		assertTrue(dangers.isInBlast(3.0, 8.0, 200))
		assertFalse(dangers.isInBlast(3.0, AtonedDangers.BLAST_RADIUS + 0.1, 200))
		assertTrue(dangers.isBlastPending(100 + AtonedDangers.BLAST_TICKS))
		assertFalse(dangers.isBlastPending(100 + AtonedDangers.BLAST_TICKS + 1), "it stayed up to the lightning")
		dangers.follow(5.0, 0.0, isBooming = true, tick = 400)
		assertTrue(dangers.isBlastPending(500), "the next one")
		assertEquals(hypot(5.0, 1.0), dangers.fromBlast(0.0, 1.0))
		dangers.clear()
		assertFalse(dangers.isBlastPending(500))
	}
}
