package de.xclipsen.ircbridge.fairysouls

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorkshopSeasonTest {
	private fun isOpen(time: String) = WorkshopSeason.isOpen(Instant.parse(time).toEpochMilli())

	@Test
	fun `all of December in New York`() {
		assertTrue(isOpen("2026-12-01T05:00:00Z"))
		assertTrue(isOpen("2026-12-29T12:00:00Z"))
		assertTrue(isOpen("2027-01-01T04:59:59Z"))
	}

	@Test
	fun `ten hours and twenty minutes every five days and four hours`() {
		val hour = 3_600_000L
		val start = Instant.parse("2027-02-01T00:00:00Z").toEpochMilli()
		val open = (0 until 124 * 60).map { WorkshopSeason.isOpen(start + it * 60_000L) }
		assertEquals(620, open.count { it })
		for (minute in listOf(0, 700, 4_321)) assertEquals(open[minute], WorkshopSeason.isOpen(start + minute * 60_000L + 124 * hour))
		// Day 1 of year 1 is in Early Spring.
		assertFalse(WorkshopSeason.isOpen(1_559_829_300_000L + 446_400_000L * 14))
		assertTrue(WorkshopSeason.isOpen(1_559_829_300_000L + 446_400_000L * 14 - 1))
	}
}
