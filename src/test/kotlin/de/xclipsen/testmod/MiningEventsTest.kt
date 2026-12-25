package de.xclipsen.testmod

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Regeneration queue, the Mithril Gourmand timeline and the Mining Spread rule of the fake server. */
class MiningEventsTest {
	@Test
	fun `ores regenerate in due order and a reschedule replaces the old entry`() {
		val regen = MiningRegen<String>()
		regen.schedule(1, due = 30, state = "a")
		regen.schedule(2, due = 10, state = "b")
		regen.schedule(1, due = 20, state = "a2")
		assertTrue(regen.isPending(1))
		assertEquals("a2", regen.pendingState(1))
		assertEquals(emptyList(), regen.due(9))
		assertEquals(listOf(2L to "b", 1L to "a2"), regen.due(30))
		assertFalse(regen.isPending(1))
		assertEquals(0, regen.size)
	}

	@Test
	fun `drainAll returns everything still waiting`() {
		val regen = MiningRegen<String>()
		regen.schedule(1, 100, "a")
		regen.schedule(2, 200, "b")
		assertEquals(setOf(1L to "a", 2L to "b"), regen.drainAll().toSet())
		assertEquals(emptyList(), regen.due(1000))
	}

	@Test
	fun `the Gourmand starts, warns one minute before the end and ends`() {
		val gourmand = MithrilGourmand()
		gourmand.start(now = 0, durationTicks = 6000)
		assertEquals(listOf(MithrilGourmand.Line.STARTED), gourmand.tick(0))
		assertTrue(gourmand.active)
		assertEquals(emptyList(), gourmand.tick(4799))
		assertEquals(listOf(MithrilGourmand.Line.LEAVING), gourmand.tick(4800))
		assertEquals(1, gourmand.ticksLeft(5999))
		assertEquals(listOf(MithrilGourmand.Line.ENDED), gourmand.tick(6000))
		assertFalse(gourmand.active)
		assertEquals(emptyList(), gourmand.tick(7000))
	}

	@Test
	fun `a short or ended Gourmand sends no leaving line`() {
		val short = MithrilGourmand()
		short.start(0, 600)
		assertEquals(listOf(MithrilGourmand.Line.STARTED), short.tick(0))
		assertEquals(listOf(MithrilGourmand.Line.ENDED), short.tick(600))

		val ended = MithrilGourmand()
		ended.start(0, 6000)
		ended.tick(0)
		ended.end()
		assertEquals(listOf(MithrilGourmand.Line.ENDED), ended.tick(1))
		assertEquals(emptyList(), ended.tick(4800))
	}

	@Test
	fun `Mining Spread takes the hundreds and the rest as a chance`() {
		val random = Random(1)
		assertEquals(0, MiningSpreadRule.extraBlocks(0.0, random))
		assertEquals(1, MiningSpreadRule.extraBlocks(100.0, random))
		val samples = List(10_000) { MiningSpreadRule.extraBlocks(250.0, random) }
		assertTrue(samples.all { it == 2 || it == 3 })
		assertEquals(2.5, samples.average(), 0.05)
		assertEquals(0.136, List(20_000) { MiningSpreadRule.extraBlocks(13.6, random) }.average(), 0.01)
	}

	@Test
	fun `Mining Spread picks the nearest ring first`() {
		val picked = MiningSpreadRule.pick(3, maxRing = 3, random = Random(2)) { _, _, _ -> true }
		assertEquals(3, picked.size)
		assertTrue(picked.all { offset -> offset.maxOf { kotlin.math.abs(it) } == 1 })
		assertEquals(3, picked.map { it.toList() }.toSet().size)
	}

	@Test
	fun `Mining Spread moves out a ring only when the nearer one runs out`() {
		val eligible = setOf(listOf(1, 0, 0), listOf(2, 0, 0), listOf(0, 0, 3))
		val picked = MiningSpreadRule.pick(5, maxRing = 3, random = Random(3)) { dx, dy, dz -> listOf(dx, dy, dz) in eligible }
		assertEquals(listOf(listOf(1, 0, 0), listOf(2, 0, 0), listOf(0, 0, 3)), picked.map { it.toList() })
	}
}
