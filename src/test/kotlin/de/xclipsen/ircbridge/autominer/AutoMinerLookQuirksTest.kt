package de.xclipsen.ircbridge.autominer

import java.util.Random
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The miner's pauses between blocks: rare, short, and mostly sideways or upwards glances. */
class AutoMinerLookQuirksTest {
	@Test
	fun `short turns never hesitate, long ones rarely and briefly`() {
		val quirks = AutoMinerLookQuirks(Random(3L))
		repeat(2000) { assertEquals(0, quirks.hesitationTicks(30.0)) }
		var count = 0
		repeat(10_000) {
			val ticks = quirks.hesitationTicks(60.0)
			if (ticks > 0) {
				count++
				assertTrue(ticks in AutoMinerLookQuirks.HESITATE_MIN_TICKS..AutoMinerLookQuirks.HESITATE_MAX_TICKS, "hesitation of $ticks ticks")
			}
		}
		assertTrue(count in 800..1200, "about one long turn in ten hesitates ($count of 10000)")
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
	fun `the pauses cost about two percent of the mining time`() {
		// A block every 13 ticks, 40 % of the turns long; a hesitation also loses the carry-over (about 2 ticks), a
		// glance about 6 ticks more than its own length (turn back, lost carry-over).
		val quirks = AutoMinerLookQuirks(Random(9L))
		quirks.reset(0L)
		val random = Random(11L)
		var tick = 0L
		var lost = 0L
		repeat(20_000) {
			tick += 13
			if (quirks.glanceDue(tick)) {
				val ticks = quirks.glanceTicks()
				quirks.glanced(tick)
				lost += ticks + 6
				tick += ticks + 6
				return@repeat
			}
			val ticks = quirks.hesitationTicks(if (random.nextDouble() < 0.4) 60.0 else 20.0)
			if (ticks > 0) {
				lost += ticks + 2
				tick += ticks + 2
			}
		}
		val share = lost.toDouble() / tick
		assertTrue(share < 0.03, "pauses cost ${share * 100} % of the time")
	}
}
