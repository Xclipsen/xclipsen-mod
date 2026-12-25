package de.xclipsen.ircbridge.autominer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlayerInWayTest {
	private val inWay = PlayerInWay()

	/** The first tick (from [from]) at which reports every [every] ticks stop the run, or -1 within [ticks]. */
	private fun stuckAfter(every: Long, ticks: Long, from: Long = 1_000L): Long {
		for (tick in from..from + ticks step every) {
			inWay.blocked(tick)
			if (inWay.stuck) return tick - from
		}
		return -1L
	}

	@Test
	fun `a player who hides all the ore stops the run after 10 s`() {
		// The block rests first, then every pick while waiting (10 ticks) finds the ore hidden.
		inWay.blocked(1_000L)
		assertFalse(inWay.stuck)
		assertEquals(PlayerInWay.LIMIT_TICKS - 50L, stuckAfter(every = 10L, ticks = 400L, from = 1_050L))
	}

	@Test
	fun `a mined block starts the time over`() {
		assertEquals(-1L, stuckAfter(every = 10L, ticks = 190L))
		inWay.cleared()
		assertFalse(inWay.isBlocked(1_191L))
		assertEquals(-1L, stuckAfter(every = 10L, ticks = 190L, from = 1_200L))
	}

	@Test
	fun `a player who only passes now and then never stops a slow dig`() {
		assertEquals(-1L, stuckAfter(every = PlayerInWay.FORGET_TICKS + 1, ticks = 10_000L))
		assertEquals(0L, inWay.lostTicks)
	}

	@Test
	fun `walks aside that end behind the player again count, each up to the cap`() {
		// Every 80 ticks the player is in the way once more: the walks count 60 each.
		assertEquals(320L, stuckAfter(every = 80L, ticks = 1_000L))
	}

	@Test
	fun `in the way means reported a moment ago`() {
		assertFalse(inWay.isBlocked(1_000L))
		inWay.blocked(1_000L)
		assertTrue(inWay.isBlocked(1_000L + PlayerInWay.MAX_GAP_TICKS))
		assertFalse(inWay.isBlocked(1_001L + PlayerInWay.MAX_GAP_TICKS))
		// Longer than a hidden block rests: the pick after the rest still finds the run waiting for the player.
		assertTrue(PlayerInWay.REST_TICKS < PlayerInWay.MAX_GAP_TICKS)
	}
}
