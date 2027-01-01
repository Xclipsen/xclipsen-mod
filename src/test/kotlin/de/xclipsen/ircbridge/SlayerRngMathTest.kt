package de.xclipsen.ircbridge

import kotlin.math.ceil
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SlayerRngMathTest {
	@Test
	fun `one pass finds the same removal as trying every one on its own`() {
		for (goal in listOf(1_000L, 12_345L, 100_000L)) for (gain in listOf(150L, 500L, 1_875L)) for (odds in listOf(0.0005, 0.004, 0.06, 0.5)) {
			for (magicFind in listOf(0, 280)) {
				val useMagicFind = magicFind > 0
				assertEquals(
					slow(goal, gain, odds, useMagicFind, magicFind), SlayerRngMath.removalThreshold(goal, gain, odds, useMagicFind, magicFind),
					"goal $goal, gain $gain, odds $odds, magic find $magicFind",
				)
			}
		}
	}

	@Test
	fun `thousands of bosses are no work for a frame`() {
		val start = System.nanoTime()
		SlayerRngMath.removalThreshold(1_000_000L, 5L, 0.0002, true, 300)
		assertTrue(System.nanoTime() - start < 2_000_000_000L)
	}

	@Test
	fun `unknown values keep the drop selected`() {
		assertEquals(500L, SlayerRngMath.removalThreshold(500L, 0L, 0.1, false, 0))
		assertEquals(500L, SlayerRngMath.removalThreshold(500L, 5L, 0.0, false, 0))
	}

	/** The calculation as it was: every threshold for itself, from the full meter back. */
	private fun slow(goal: Long, gain: Long, odds: Double, useMagicFind: Boolean, magicFind: Int): Long {
		val steps = ceil(goal.toDouble() / gain).toInt().coerceAtLeast(1)
		var best = 0L
		var bestValue = Double.NEGATIVE_INFINITY
		for (thresholdStep in 0..steps) {
			val threshold = min(goal, thresholdStep * gain)
			var drops = 1.0
			var bosses = 1.0
			for (step in steps - 1 downTo 0) {
				val xp = min(goal, step * gain)
				val selected = xp < threshold
				var chance = (odds * if (selected) 1.0 + 2.0 * xp / goal else 1.0).coerceIn(0.0, 1.0)
				if (useMagicFind && chance < 0.05) chance *= 1.0 + magicFind / 100.0
				chance = chance.coerceIn(0.0, 1.0)
				val stay = if (selected) 1.0 - chance else 1.0
				drops = chance + stay * drops
				bosses = 1.0 + stay * bosses
			}
			val value = drops / bosses.coerceAtLeast(1.0)
			if (value > bestValue * 1.0005) {
				bestValue = value
				best = threshold
			}
		}
		return best
	}
}
