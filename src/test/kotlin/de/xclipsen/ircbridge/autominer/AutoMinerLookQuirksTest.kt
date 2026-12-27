package de.xclipsen.ircbridge.autominer

import java.util.Random
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The miner's pauses between blocks: a short reaction, and rare glances, mostly sideways or upwards. */
class AutoMinerLookQuirksTest {
	@Test
	fun `the reaction to a break is mostly a tick, never long`() {
		val quirks = AutoMinerLookQuirks(Random(3L))
		val counts = IntArray(AutoMinerLookQuirks.REACTION_MAX_TICKS + 1)
		repeat(10_000) { counts[quirks.reactionTicks()]++ }
		assertTrue(counts[1] in 6200..7200, "a tick: ${counts.toList()}")
		assertTrue(counts[0] in 1500..2400, "at once: ${counts.toList()}")
		assertTrue(counts[2] in 700..1500, "two ticks: ${counts.toList()}")
		assertTrue(counts.drop(3).sum() in 50..400, "slow: ${counts.toList()}")
	}

	@Test
	fun `a glance comes every one to two minutes`() {
		val quirks = AutoMinerLookQuirks(Random(5L))
		var tick = 1000L
		quirks.reset(tick)
		val gaps = ArrayList<Long>()
		var last = tick
		while (gaps.size < 50) {
			tick++
			if (!quirks.glanceDue(tick)) continue
			gaps += tick - last
			last = tick
			quirks.glanced(tick)
		}
		assertTrue(gaps.all { it in AutoMinerLookQuirks.GLANCE_MIN_GAP_TICKS..AutoMinerLookQuirks.GLANCE_MAX_GAP_TICKS }, "gaps $gaps")
		quirks.postponeGlance(tick)
		assertFalse(quirks.glanceDue(tick + AutoMinerLookQuirks.GLANCE_RETRY_MIN_TICKS - 1), "a postponed glance waits")
		assertTrue(quirks.glanceDue(tick + AutoMinerLookQuirks.GLANCE_RETRY_MAX_TICKS), "and then comes")
	}

	@Test
	fun `glances turn 10 to 25 degrees, mostly sideways or up`() {
		val quirks = AutoMinerLookQuirks(Random(7L))
		val turn = DoubleArray(2)
		var up = 0
		var left = 0
		repeat(5000) {
			quirks.glanceOffset(turn)
			val degrees = hypot(turn[0], turn[1])
			assertTrue(degrees in 10.0 - 1.0E-9..25.0 + 1.0E-9, "glance of $degrees°")
			// Down at most half of it (120° from straight up).
			assertTrue(turn[1] <= degrees * 0.5 + 1.0E-9, "pitch ${turn[1]} of $degrees°")
			if (turn[1] < 0.0) up++
			if (turn[0] < 0.0) left++
			assertTrue(quirks.glanceTicks() in AutoMinerLookQuirks.GLANCE_MIN_TICKS..AutoMinerLookQuirks.GLANCE_MAX_TICKS)
		}
		assertTrue(up > 3000, "mostly upwards ($up of 5000)")
		assertTrue(left in 2200..2800, "both sides alike ($left of 5000 left)")
	}

	@Test
	fun `the glances cost about one percent of the mining time`() {
		// A block every 8 ticks; a glance costs about 6 ticks more than its own length (the turn back, the lost carry-over).
		val quirks = AutoMinerLookQuirks(Random(9L))
		quirks.reset(0L)
		var tick = 0L
		var lost = 0L
		repeat(20_000) {
			tick += 8
			if (!quirks.glanceDue(tick)) return@repeat
			val ticks = quirks.glanceTicks() + 6
			quirks.glanced(tick)
			lost += ticks
			tick += ticks
		}
		val share = lost.toDouble() / tick
		assertTrue(share in 0.002..0.02, "glances cost ${share * 100} % of the time")
	}
}
