package de.xclipsen.ircbridge.minigame.core

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AiBudgetTest {
	/** A game that never ends: every search depth is three times larger than the one before. */
	private object EndlessGame : SearchModel<Int, Int> {
		override fun mover(state: Int): Int = state % 2

		override fun actions(state: Int): List<Int> = listOf(0, 1, 2)

		override fun play(state: Int, action: Int): Int = state + 1

		override fun terminalValue(state: Int, seat: Int): Int? = null

		override fun evaluate(state: Int, seat: Int): Int = 0
	}

	@Test
	fun cancelledBudgetExpiresAtOnce() {
		val stop = AtomicBoolean(false)
		val budget = AiBudget.unlimited().cancelledWhen { stop.get() }
		assertFalse(budget.expired())
		assertFalse(budget.cancelled)
		assertTrue(budget.remainingMillis() > 0L)
		stop.set(true)
		assertTrue(budget.expired())
		assertTrue(budget.cancelled)
		assertEquals(0L, budget.remainingMillis())
		assertFalse(AiBudget.unlimited().expired(), "a plain budget is never cancelled")
	}

	@Test
	fun cancelChecksCombine() {
		val first = AtomicBoolean(false)
		val second = AtomicBoolean(false)
		val budget = AiBudget.unlimited().cancelledWhen { first.get() }.cancelledWhen { second.get() }
		assertFalse(budget.expired())
		second.set(true)
		assertTrue(budget.expired())
		second.set(false)
		first.set(true)
		assertTrue(budget.expired())
	}

	@Test
	fun cancellingStopsARunningSearchEarly() {
		var polls = 0
		// Without the cancel check this search would run for hours (depth 40 of a 3-way tree).
		val budget = AiBudget.unlimited().cancelledWhen { ++polls > 20_000 }
		val started = System.nanoTime()
		val result = GameSearch.bestAction(EndlessGame, 0, seat = 0, maxDepth = 40, budget = budget, random = Random(1))
		val elapsedMillis = (System.nanoTime() - started) / 1_000_000L
		assertNotNull(result.action, "a cancelled search still returns its last completed depth")
		assertTrue(result.completedDepth in 1 until 40, "the search stopped early, completed depth ${result.completedDepth}")
		assertTrue(polls > 20_000, "the search kept polling until it was cancelled")
		assertTrue(elapsedMillis < 5_000L, "cancelled search took $elapsedMillis ms")
	}

	@Test
	fun cancellingFromAnotherThreadStopsTheSearch() {
		val stop = AtomicBoolean(false)
		val budget = AiBudget.unlimited().cancelledWhen { stop.get() }
		val canceller = Thread {
			Thread.sleep(50L)
			stop.set(true)
		}.apply {
			isDaemon = true
			start()
		}
		val started = System.nanoTime()
		val result = GameSearch.bestAction(EndlessGame, 0, seat = 0, maxDepth = 40, budget = budget, random = Random(2))
		val elapsedMillis = (System.nanoTime() - started) / 1_000_000L
		canceller.join(1_000L)
		assertNotNull(result.action)
		assertTrue(elapsedMillis < 5_000L, "cancelled search took $elapsedMillis ms")
	}
}
