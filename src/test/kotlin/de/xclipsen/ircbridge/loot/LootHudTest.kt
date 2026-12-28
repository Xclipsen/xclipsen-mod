package de.xclipsen.ircbridge.loot

import kotlin.test.Test
import kotlin.test.assertEquals

class LootHudTest {
	private fun lines(data: LootSnapshot): List<List<String>> =
		LootHud.rows(data).map { listOf(it.label.string, it.value.string, it.extra?.string.orEmpty()) }

	@Test
	fun `the editor example shows every part of the HUD`() {
		assertEquals(
			listOf(
				listOf("Place", "Hub", ""),
				listOf("Kills", "1,204", "1.0K/h"),
				listOf("  Crypt Ghoul", "1,100", "917/h"),
				listOf("  Golden Ghoul", "104", "87/h"),
				listOf("Coins", "1.28M", "1.07M/h"),
				listOf("Drops", "92.1K", "76.7K/h"),
				listOf("  Enchanted Rotten Flesh", "38", "49.5K"),
				listOf("  Golden Powder", "12", "28.2K"),
				listOf("  Enchanted Bone", "9", "10.1K"),
				listOf("  +3 more", "431", "4.3K"),
				listOf("Profit", "1.37M", "1.14M/h"),
				listOf("Uptime", "1h 12m", "run 24m 10s"),
				listOf("Price", "Instant Sell", "1 unpriced"),
			),
			lines(LootHud.EXAMPLE),
		)
	}

	@Test
	fun `unpriced and pending drops, one mob, the lifetime and the first minute`() {
		fun drop(id: String, pending: Boolean) =
			LootDropRow(id, id.lowercase(), 2, null, pending = pending)
		val data = LootHud.EXAMPLE.copy(
			scope = LootScope.Lifetime,
			running = false,
			activeMs = 30_000L,
			runs = 1,
			kills = 3,
			killsPerHour = null,
			killRows = listOf(LootKillRow("Crypt Ghoul", 3, null)),
			coins = 0.0,
			coinsPerHour = null,
			drops = listOf(drop("BONE", pending = true), drop("A_VERY_LONG_ITEM_NAME_THAT_GOES_ON", pending = false)),
			otherDrops = 0,
			otherDropsValue = 0.0,
			dropKinds = 2,
			dropsValue = 0.0,
			dropsValuePerHour = null,
			unpricedKinds = 1,
			pendingKinds = 1,
			profit = 0.0,
			profitPerHour = null,
			priceNote = null,
		)
		assertEquals(
			listOf(
				listOf("Kills", "3", "-/h"),
				listOf("Coins", "0", "-/h"),
				listOf("Drops", "0", "-/h"),
				listOf("  bone", "2", "…"),
				listOf("  a_very_long_item_name_t…", "2", "?"),
				listOf("Profit", "0", "-/h"),
				listOf("Uptime", "30s", ""),
				listOf("Price", "Instant Sell", "1 unpriced, 1 pending"),
			),
			lines(data),
		)
	}

	@Test
	fun `a run in the Rift shows Motes and the counts of its drops`() {
		val data = LootHud.EXAMPLE.copy(
			placeId = "the_rift",
			placeName = "The Rift",
			activeMs = 3_600_000L,
			runs = 1,
			kills = 90,
			killsPerHour = 90.0,
			killRows = listOf(LootKillRow("Splatter", 90, 90.0)),
			coins = 0.0,
			coinsPerHour = 0.0,
			motes = 13_500.0,
			motesPerHour = 13_500.0,
			inRift = true,
			drops = listOf(LootDropRow("HEMOVIBE", "Hemovibe", 21, null, countOnly = true)),
			otherDrops = 4,
			otherDropsValue = 0.0,
			dropKinds = 2,
			dropsValue = 0.0,
			dropsValuePerHour = 0.0,
			unpricedKinds = 0,
			profit = 0.0,
			profitPerHour = 0.0,
		)
		assertEquals(
			listOf(
				listOf("Place", "The Rift", ""),
				listOf("Kills", "90", "90/h"),
				listOf("Motes", "13.5K", "13.5K/h"),
				listOf("Drops", "25", ""),
				listOf("  Hemovibe", "21", ""),
				listOf("  +1 more", "4", ""),
				listOf("Uptime", "1h 00m", ""),
			),
			lines(data),
		)
		// With coins in the same tally (a session on two islands) both sides show.
		val mixed = lines(data.copy(coins = 5_000.0, profit = 5_000.0)).map { it.first() }
		assertEquals(listOf("Place", "Kills", "Coins", "Motes", "Drops", "  Hemovibe", "  +1 more", "Profit", "Uptime", "Price"), mixed)
	}
}
