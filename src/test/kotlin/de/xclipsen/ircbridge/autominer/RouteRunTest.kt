package de.xclipsen.ircbridge.autominer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RouteRunTest {
	private var now = 1_000_000L

	private fun run(vararg regrowMs: Long, longestStayMs: Long = Long.MAX_VALUE) =
		RouteRun(regrowMs.mapIndexed { i, ms -> RouteSpot(i, i.toLong(), setOf("umber"), "Umber", ms) }, longestStayMs).apply { start(0, now) }

	/** Arrives, mines [blocks] in [stayMs] and goes on. */
	private fun RouteRun.visit(blocks: Int, stayMs: Long = 1_000L): Boolean {
		arrive(now)
		repeat(blocks) { blockGone() }
		now += stayMs
		return leave(now)
	}

	@Test
	fun `the spots come round in order from the first one`() {
		val run = RouteRun(List(4) { RouteSpot(it, it.toLong(), setOf("umber"), "Umber", 2_500L) }, Long.MAX_VALUE)
		run.start(2, now)
		val order = List(6) { run.at.also { _ -> run.visit(blocks = 5) } }
		assertEquals(listOf(2, 3, 0, 1, 2, 3), order)
		assertEquals(2, run.rounds)
		assertEquals(4_000L, run.lastRoundMs)
		assertEquals(0, run.passedOver)
	}

	@Test
	fun `a spot taken from beside it is walked to there from then on`() {
		val run = run(0L, 0L)
		assertEquals(0L, run.cell)
		run.arrive(now, beside = 77L)
		run.leave(now)
		assertEquals(1L, run.cell)
		run.visit(5)
		assertEquals(77L, run.cell)
		assertEquals(0L, run.spot.cell)
	}

	@Test
	fun `a spot whose ore is not back yet is passed over`() {
		val run = run(2_000L, 60_000L, 2_000L)
		run.visit(5)
		run.visit(5)
		run.visit(5)
		assertEquals(0, run.at)
		run.visit(5)
		assertEquals(2, run.at)
		assertEquals(1, run.passedOver)
	}

	@Test
	fun `with nothing back yet the run waits at the spot due first`() {
		val run = run(60_000L, 50_000L)
		run.visit(5)
		run.visit(5)
		assertEquals(1, run.at)
		run.arrive(now)
		assertTrue(run.waits(now))
		repeat(5) { assertFalse(run.take(null, 4.0, now)) }
		assertFalse(run.isDone)
		now += 50_000L
		assertFalse(run.waits(now))
		assertTrue(run.take(3.0, 4.0, now))
	}

	@Test
	fun `a spot is done once two looks in a row find no good break`() {
		val run = run(2_000L, 2_000L)
		assertFalse(run.take(4.0, 4.0, now), "nothing is mined on the way")
		run.arrive(now)
		assertTrue(run.take(2.4, 4.0, now))
		assertFalse(run.take(2.3, 4.0, now))
		assertTrue(run.take(3.0, 4.0, now), "the choice strays from the best block now and then")
		assertFalse(run.take(1.0, 4.0, now))
		assertFalse(run.isDone)
		assertFalse(run.take(null, 1.0, now))
		assertTrue(run.isDone)
		assertFalse(run.take(4.0, 4.0, now))
		run.leave(now)
		assertFalse(run.isDone)
		assertFalse(run.arrived)
	}

	@Test
	fun `looks ahead while one block is dug count as one`() {
		val run = run(2_000L, 2_000L)
		run.arrive(now)
		repeat(5) { assertFalse(run.take(null, 4.0, now, during = 7L)) }
		assertFalse(run.isDone)
		assertTrue(run.take(4.0, 4.0, now), "the fresh look after the break")
		assertFalse(run.take(null, 4.0, now, during = 7L))
		assertFalse(run.take(null, 4.0, now, during = 8L))
		assertTrue(run.isDone)
	}

	@Test
	fun `pushed away from the spot the visit goes on where it was`() {
		val run = run(60_000L)
		run.arrive(now)
		run.blockGone()
		run.lost()
		assertFalse(run.arrived)
		run.arrive(now)
		run.leave(now)
		assertEquals(0, run.foundEmpty)
		run.arrive(now)
		assertTrue(run.waits(now))
	}

	@Test
	fun `a stay ends after the longest one, counted from when the ore is back`() {
		val run = run(50_000L, longestStayMs = 20_000L)
		run.visit(5)
		run.arrive(now)
		now += 60_000L
		run.tick(now)
		assertFalse(run.isDone)
		now += 11_000L
		run.tick(now)
		assertTrue(run.isDone)
	}

	@Test
	fun `spots emptied by others are gone through and end in a wait that counts as idle`() {
		val run = run(60_000L, 60_000L, 60_000L)
		repeat(3) { run.visit(blocks = 0) }
		assertEquals(3, run.foundEmpty)
		assertEquals(0, run.at)
		run.arrive(now)
		assertFalse(run.waits(now))
	}

	@Test
	fun `the time with empty spots only counts once all of them were empty in a row`() {
		val run = run(60_000L, 60_000L, 60_000L)
		run.visit(blocks = 0)
		run.visit(blocks = 5)
		run.visit(blocks = 0)
		run.visit(blocks = 0, stayMs = 8_000L)
		assertEquals(0L, run.dryMs(now))
		assertEquals(1, run.at)
		run.arrive(now)
		run.tick(now)
		assertTrue(run.waits(now), "for ore the run mined itself: no idle time")
		now += 60_000L
		run.leave(now)
		assertEquals(0L, run.dryMs(now))
		run.visit(blocks = 0, stayMs = 20_000L)
		run.visit(blocks = 0, stayMs = 10_000L)
		assertEquals(30_000L, run.dryMs(now))
		run.arrive(now)
		run.blockGone()
		assertEquals(0L, run.dryMs(now))
	}

	@Test
	fun `taken away to the camp the run comes back to a spot it had not begun`() {
		val run = run(60_000L, 60_000L)
		run.arrive(now)
		run.breakOff(now)
		assertEquals(0, run.at)
		assertFalse(run.arrived)
		run.arrive(now)
		run.blockGone()
		run.breakOff(now)
		assertEquals(1, run.at)
		assertEquals(0, run.foundEmpty)
	}

	@Test
	fun `a spot without a way is left out`() {
		val run = run(2_000L, 2_000L, 2_000L)
		assertTrue(run.noWay(now))
		assertEquals(1, run.at)
		run.visit(5, stayMs = 3_000L)
		run.visit(5, stayMs = 3_000L)
		assertEquals(1, run.at)
		assertTrue(run.noWay(now))
		assertFalse(run.noWay(now))
	}

	@Test
	fun `on another server everything is there again`() {
		val run = run(60_000L, 60_000L)
		run.visit(5)
		run.visit(5)
		run.forgetMined()
		run.arrive(now)
		assertFalse(run.waits(now))
		run.visit(blocks = 0)
		run.visit(blocks = 0, stayMs = 40_000L)
		assertTrue(run.dryMs(now) > 0)
		run.forgetMined()
		assertEquals(0L, run.dryMs(now), "the empty spots were the old server's")
	}

	@Test
	fun `a route of one spot waits there`() {
		val run = run(60_000L)
		assertTrue(run.visit(5))
		assertEquals(0, run.at)
		assertFalse(run.arrived)
		run.arrive(now)
		assertTrue(run.waits(now))
	}
}
