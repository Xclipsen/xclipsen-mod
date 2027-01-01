package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.TrackerCounts
import de.xclipsen.ircbridge.TrackerSyncState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LootCountsTest {
	private fun totals() = LootTotals().also {
		it.activeMs = 3_600_000L
		it.runs = 2L
		it.coins = 1_500.5
		it.costs = 50_000.0
		it.motes = 12.0
		it.kills["Crypt Ghoul"] = 30L
		it.kills["Golden Ghoul"] = 4L
		it.items["GOLDEN_POWDER"] = LootItem().also { item -> item.name = "Golden Powder"; item.count = 12L }
		it.items["HEMOVIBE"] = LootItem().also { item -> item.name = "Hemovibe"; item.count = 7L; item.rift = true }
	}

	@Test
	fun `totals come back the same, so a commit finds nothing that changed`() {
		val counts = LootCounts.of(totals())
		assertEquals(mapOf("kill:Crypt Ghoul" to 30L, "kill:Golden Ghoul" to 4L, "GOLDEN_POWDER" to 12L, "rift:HEMOVIBE" to 7L), counts.items)
		assertEquals(34.0, counts.counter("kills"))

		val back = LootCounts.totals(counts, mapOf("GOLDEN_POWDER" to "Golden Powder")).sanitized()
		assertTrue(LootCounts.of(back).growthSince(counts, LootCounts::isDrop).isEmpty())
		assertEquals("Golden Powder", back.items["GOLDEN_POWDER"]?.name)
		assertEquals("Hemovibe", back.items["HEMOVIBE"]?.name, "the words of the id without a known name")
		assertTrue(back.items.getValue("HEMOVIBE").rift)
	}

	@Test
	fun `a tally holds fewer kinds than a record, what it leaves out is not taken back`() {
		val record = TrackerCounts().also { for (index in 1..LootTotals.MAX_ITEMS + 10) it.items["ITEM_$index"] = index.toLong() }
		val sync = TrackerSyncState(movable = LootCounts::isDrop) { "request-1" }
		val shown = LootCounts.of(LootCounts.totals(sync.adopt(3L, record), emptyMap()))
		sync.onShown(shown)
		assertEquals(LootTotals.MAX_ITEMS, shown.items.size)
		assertTrue(!sync.commit(shown))
		assertEquals(record.items, sync.projected().items)
	}

	@Test
	fun `an item under both keys counts together and not as a Rift item`() {
		val counts = LootCounts.of(totals()).also { it.items["HEMOVIBE"] = 1L }
		val item = LootCounts.totals(counts, emptyMap()).items.getValue("HEMOVIBE")
		assertEquals(8L, item.count)
		assertTrue(!item.rift)
	}

	@Test
	fun `the names come from the file and from the places`() {
		val tally = ProfitTally()
		val file = LootFile().also {
			it.names = mutableMapOf("BONE" to "Bone")
			it.places = mutableMapOf("hub" to LootPlaceFile().also { place -> place.totals = totals() })
		}
		LootFiles.adopt(file, tally, 0L)
		assertEquals(mapOf("BONE" to "Bone", "GOLDEN_POWDER" to "Golden Powder", "HEMOVIBE" to "Hemovibe"), LootFiles.names(file, tally))
	}
}
