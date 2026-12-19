package de.xclipsen.testmod

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Run statistics of the mining sim: powder, families, idle time and break timing. */
class MiningStatsTest {
	@Test
	fun `powder counts 1, 2 and 5 per Mithril tier and Titanium apart`() {
		val stats = MiningStats()
		stats.reset(0)
		stats.onBreak("mithril", MiningStats.Tier.GRAY, bySpread = false)
		stats.onBreak("mithril", MiningStats.Tier.PRISMARINE, bySpread = false)
		stats.onBreak("mithril", MiningStats.Tier.LIGHT_BLUE, bySpread = true)
		stats.onBreak(MiningStats.TITANIUM, null, bySpread = false)
		assertEquals(8, stats.powder)
		assertEquals(4, stats.blocks)
		assertEquals(3, stats.count("mithril"))
		assertEquals(1, stats.count(MiningStats.TITANIUM))
	}

	@Test
	fun `per minute values and tick uses follow the counted ticks`() {
		val stats = MiningStats()
		stats.reset(0)
		repeat(600) { stats.tick(MiningDig.TickUse.DIGGING) }
		repeat(600) { stats.tick(MiningDig.TickUse.IDLE) }
		repeat(30) { stats.onBreak("mithril", MiningStats.Tier.GRAY, false) }
		assertEquals(30.0, stats.perMinute(stats.blocks), 1e-9)
		assertEquals(600, stats.ticksSpent(MiningDig.TickUse.IDLE))
		val lines = stats.summaryLines()
		assertTrue(lines.any { "blocks/min=30.0" in it }, lines.toString())
		assertTrue(lines.any { "idle=600 (50.0%)" in it }, lines.toString())
	}

	@Test
	fun `break timing groups by family and expected ticks`() {
		val stats = MiningStats()
		stats.reset(0)
		stats.onSample(MiningStats.BreakSample("mithril", 5, 5, 0, 0))
		stats.onSample(MiningStats.BreakSample("mithril", 5, 5, 0, 0))
		stats.onSample(MiningStats.BreakSample("mithril", 5, 2, 3, 0))
		stats.onSample(MiningStats.BreakSample("titanium", 20, 20, 0, 0))
		assertEquals(
			listOf(
				"breaks mithril expected=5t n=3 observed=2t x1,5t x2 plainExact=2/2 carried=1 resumed=0",
				"breaks titanium expected=20t n=1 observed=20t x1 plainExact=1/1 carried=0 resumed=0",
			),
			stats.breakTimingLines(),
		)
	}

	@Test
	fun `reset clears everything`() {
		val stats = MiningStats()
		stats.onBreak("mithril", MiningStats.Tier.GRAY, false)
		stats.onTastyMithril()
		stats.tick(MiningDig.TickUse.DIGGING)
		stats.reset(100)
		assertEquals(0, stats.blocks)
		assertEquals(0, stats.tastyMithril)
		assertEquals(0, stats.totalTicks)
	}
}
