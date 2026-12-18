package de.xclipsen.ircbridge.spotfarm

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpotFarmClicksTest {
	@Test
	fun `the cps range is ordered and bounded`() {
		assertEquals(8..12, SpotFarmClicks.range(12, 8))
		assertEquals(1..20, SpotFarmClicks.range(0, 50))
	}

	@Test
	fun `click intervals stay between the fastest and the slowest cps`() {
		val random = Random(42L)
		val intervals = List(2_000) { SpotFarmClicks.intervalMs(8, 12, random) }
		assertTrue(intervals.all { it in 83L..125L }, "8..12 CPS: ${intervals.min()}..${intervals.max()}")
		assertTrue(intervals.distinct().size > 20, "the intervals vary")
		assertEquals(50L, SpotFarmClicks.intervalMs(20, 20, random))
		assertEquals(1_000L, SpotFarmClicks.intervalMs(1, 1, random))
	}
}
