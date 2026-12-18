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
				listOf("Spot", "Hub Graveyard", ""),
				listOf("Kills", "1,204", "1.0K/h"),
				listOf("  Crypt Ghoul", "1,100", "917/h"),
				listOf("  Golden Ghoul", "104", "87/h"),
				listOf("Coins", "1.28M", "1.07M/h"),
				listOf("Drops", "92.1K", "76.7K/h"),
				listOf("  Enchanted Rotten Flesh", "38", "49.5K"),
				listOf("  Golden Powder", "12", "28.2K"),
				listOf("  Enchanted Bone", "9", "~10.1K"),
				listOf("  +3 more", "431", "4.3K"),
				listOf("Profit", "1.37M", "1.14M/h"),
				listOf("Uptime", "1h 12m", "run 24m 10s"),
				listOf("Price", "Instant Sell", "~ Sell Offer ref, 1 unpriced"),
			),
			lines(LootHud.EXAMPLE),
		)
	}

	@Test
	fun `unpriced and pending drops, one mob, the lifetime and the first minute`() {
		fun drop(id: String, pending: Boolean) =
			LootDropRow(id, id.lowercase(), 2, null, null, null, null, "", approximate = false, pending = pending)
		val data = LootHud.EXAMPLE.copy(
			scope = LootScope.Lifetime,
			running = false,
			activeMs = 30_000L,
			runs = 1,
			kills = 3,
			killsPerHour = null,
			killRows = listOf(LootCounterRow("Crypt Ghoul", 3, null)),
			counterRows = listOf(LootCounterRow("Deaths", 1, null)),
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
				listOf("Deaths", "1", "-/h"),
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
}
