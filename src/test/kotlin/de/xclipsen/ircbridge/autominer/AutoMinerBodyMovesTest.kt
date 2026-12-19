package de.xclipsen.ircbridge.autominer

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The miner's body moves: a short sneak tap every 8 to 15 seconds, now and then a double tap. */
class AutoMinerBodyMovesTest {
	@Test
	fun `a move comes every 8 to 15 seconds and waits while the player acts`() {
		val moves = AutoMinerBodyMoves(Random(3L))
		var tick = 500L
		moves.reset(tick)
		var last = tick
		var count = 0
		while (count < 100) {
			tick++
			if (!moves.due(tick)) continue
			assertTrue(tick - last in AutoMinerBodyMoves.MIN_GAP_TICKS..AutoMinerBodyMoves.MAX_GAP_TICKS, "gap ${tick - last}")
			last = tick
			moves.moved(tick)
			count++
		}
		moves.postpone(tick)
		assertFalse(moves.due(tick + AutoMinerBodyMoves.RETRY_MIN_TICKS - 1), "a postponed move waits")
		assertTrue(moves.due(tick + AutoMinerBodyMoves.RETRY_MAX_TICKS), "and then comes")
	}

	@Test
	fun `taps are short, sometimes doubled`() {
		val moves = AutoMinerBodyMoves(Random(5L))
		var doubles = 0
		repeat(5000) {
			assertTrue(moves.tapTicks() in AutoMinerBodyMoves.TAP_MIN_TICKS..AutoMinerBodyMoves.TAP_MAX_TICKS)
			assertTrue(moves.tapGapTicks() in AutoMinerBodyMoves.TAP_GAP_MIN_TICKS..AutoMinerBodyMoves.TAP_GAP_MAX_TICKS)
			if (moves.doubleTap()) doubles++
		}
		assertTrue(doubles in 1250..1750, "about three taps in ten are double ($doubles of 5000)")
	}
}
