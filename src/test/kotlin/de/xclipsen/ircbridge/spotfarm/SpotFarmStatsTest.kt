package de.xclipsen.ircbridge.spotfarm

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpotFarmStatsTest {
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

	@Test
	fun `a session counts bot time and kills per mob`() {
		val session = SpotFarmSession()
		session.start(1_000L)
		repeat(3) { session.recordKill("Crypt Ghoul") }
		session.recordKill("Golden Ghoul")
		session.stop(61_000L)
		assertFalse(session.running)
		assertEquals(60_000L, session.activeMs(500_000L), "stopped time does not count")
		assertEquals(240.0, session.killsPerHour(500_000L))
		assertEquals(listOf("Crypt Ghoul" to 3, "Golden Ghoul" to 1), session.killsByLabel())
		session.start(100_000L)
		session.start(110_000L)
		assertEquals(2, session.runs)
		assertEquals(90_000L, session.activeMs(130_000L))
	}

	@Test
	fun `a reset while running starts a fresh session`() {
		val session = SpotFarmSession()
		session.start(1_000L)
		session.recordKill("Crypt Ghoul")
		session.reset(30_000L)
		assertTrue(session.running)
		assertEquals(0, session.kills)
		assertEquals(1, session.runs)
		assertEquals(5_000L, session.activeMs(35_000L))
		assertTrue(session.killsByLabel().isEmpty())
		session.stop(40_000L)
		session.reset(50_000L)
		assertFalse(session.running)
		assertEquals(0, session.runs)
		assertEquals(0L, session.activeMs(60_000L))
	}

	@Test
	fun `rates need a minute of bot time`() {
		assertNull(SpotFarmSession.perHour(10.0, SpotFarmSession.MIN_RATE_MS - 1))
		assertEquals(10.0, SpotFarmSession.perHour(10.0, 3_600_000L))
		assertEquals("-", SpotFarmSession.rate(null))
		assertEquals("397/h", SpotFarmSession.rate(397.0))
	}

	@Test
	fun `numbers are shortened for the hud`() {
		assertEquals("412", SpotFarmSession.compact(412.0))
		assertEquals("999", SpotFarmSession.compact(999.4))
		assertEquals("36.6K", SpotFarmSession.compact(36_600.0))
		assertEquals("5.12M", SpotFarmSession.compact(5_120_000.0))
		assertEquals("1.25B", SpotFarmSession.compact(1_250_000_000.0))
	}
}
