package de.xclipsen.ircbridge.loot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DropLedgerTest {
	private class Running {
		val tally = ProfitTally().also { it.start("graveyard", "Hub Graveyard", 0L) }
		val ledger = DropLedger(tally)

		fun count(id: String): Long = tally.session.items[id]?.count ?: 0L
	}

	// ── Inventory diff ─────────────────────────────────────────────────

	@Test
	fun `the first snapshot is a baseline and slot moves change nothing`() {
		val diff = InventoryDiff()
		assertEquals(emptyList(), diff.diff(mapOf("BONE" to InventoryDiff.Stack(10, "Bone"))))
		assertTrue(diff.hasBaseline)
		// The same 10 bones spread over two slots sum to the same count.
		assertEquals(emptyList(), diff.diff(mapOf("BONE" to InventoryDiff.Stack(10, "Bone"))))
		assertEquals(
			listOf(InventoryDiff.Change("BONE", "Bone", 3), InventoryDiff.Change("ROTTEN_FLESH", "Rotten Flesh", 2)),
			diff.diff(mapOf("BONE" to InventoryDiff.Stack(13, "Bone"), "ROTTEN_FLESH" to InventoryDiff.Stack(2, "Rotten Flesh"))),
		)
		assertEquals(listOf(InventoryDiff.Change("ROTTEN_FLESH", "Rotten Flesh", -2)), diff.diff(mapOf("BONE" to InventoryDiff.Stack(13, "Bone"))))
		diff.rebaseline()
		assertFalse(diff.hasBaseline)
		assertEquals(emptyList(), diff.diff(emptyMap()))
	}

	@Test
	fun `inventory gains count by item id`() {
		val run = Running()
		assertEquals(3L, run.ledger.onInventoryChange("BONE", "Bone", 3, 1_000L))
		assertEquals(3L, run.count("BONE"))
		assertEquals(3L, run.tally.lifetime.items["BONE"]?.count)
		assertEquals(3L, run.tally.spot("graveyard")?.totals?.items?.get("BONE")?.count)
	}

	// ── One drop, two sources ──────────────────────────────────────────

	@Test
	fun `a drop line and its item in the inventory count once`() {
		val run = Running()
		assertEquals(1L, run.ledger.onChatDrop("Golden Powder", 1, 1_000L))
		assertEquals(0L, run.ledger.onInventoryChange("GOLDEN_POWDER", "Golden Powder", 1, 1_400L))
		assertEquals(1L, run.count("GOLDEN_POWDER"))
	}

	@Test
	fun `an item seen just before its drop line counts once`() {
		val run = Running()
		assertEquals(1L, run.ledger.onInventoryChange("GOLDEN_POWDER", "Golden Powder", 1, 1_000L))
		assertEquals(0L, run.ledger.onChatDrop("Golden Powder", 1, 1_000L + DropLedger.EARLY_ITEM_MS))
		assertEquals(1L, run.count("GOLDEN_POWDER"))
		// Later than that it is another drop.
		assertEquals(1L, run.ledger.onInventoryChange("GOLDEN_POWDER", "Golden Powder", 1, 10_000L))
		assertEquals(1L, run.ledger.onChatDrop("Golden Powder", 1, 10_001L + DropLedger.EARLY_ITEM_MS))
		assertEquals(3L, run.count("GOLDEN_POWDER"))
	}

	@Test
	fun `a drop line and the sack summary count once`() {
		val run = Running()
		run.ledger.onChatDrop("Enchanted Rotten Flesh", 1, 1_000L)
		// The summary 10 s later lists that one and 7 ordinary drops that went into the sack.
		assertEquals(7L, run.ledger.onSackChange("Enchanted Rotten Flesh", 8, 11_000L))
		assertEquals(8L, run.count("ENCHANTED_ROTTEN_FLESH"))
	}

	@Test
	fun `a credit expires so a much later item counts again`() {
		val run = Running()
		run.ledger.onChatDrop("Golden Powder", 1, 1_000L)
		assertEquals(1L, run.ledger.onInventoryChange("GOLDEN_POWDER", "Golden Powder", 1, 1_001L + DropLedger.CREDIT_MS))
		assertEquals(2L, run.count("GOLDEN_POWDER"))
	}

	@Test
	fun `ordinary drops of the same item next to a rare one all count`() {
		val run = Running()
		run.ledger.onChatDrop("Bone", 1, 1_000L)
		assertEquals(2L, run.ledger.onInventoryChange("BONE", "Bone", 3, 1_200L))
		assertEquals(3L, run.count("BONE"))
	}

	@Test
	fun `the inventory re-files a chat drop under its exact id`() {
		val run = Running()
		run.ledger.onChatDrop("Enchanted Book", 1, 1_000L)
		assertEquals(1L, run.count("ENCHANTED_BOOK"))
		run.ledger.onInventoryChange("SMITE;6", "Enchanted Book", 1, 1_500L)
		assertEquals(0L, run.count("ENCHANTED_BOOK"))
		assertEquals(1L, run.count("SMITE;6"))
		assertEquals(1L, run.tally.lifetime.items["SMITE;6"]?.count)
		assertNull(run.tally.lifetime.items["ENCHANTED_BOOK"])
	}

	@Test
	fun `pets match by name without the level`() {
		val run = Running()
		run.ledger.onChatDrop("Baby Yeti", 1, 1_000L)
		run.ledger.onInventoryChange("BABY_YETI;4", "[Lvl 1] Baby Yeti", 1, 1_300L)
		assertEquals(1L, run.count("BABY_YETI;4"))
		assertEquals("Baby Yeti", run.tally.session.items["BABY_YETI;4"]?.name)
	}

	@Test
	fun `learned names give chat drops their id`() {
		val run = Running()
		run.ledger.learn("SHARD_HIDEONLEAF", "Hideonleaf Shard")
		assertEquals("SHARD_HIDEONLEAF", run.ledger.keyFor("Hideonleaf Shard"))
		assertEquals("SHARD_HIDEONRING", run.ledger.keyFor("Hideonring Shards"))
		assertEquals("REVENANT_VISCERA", run.ledger.keyFor("Revenant Viscera"))
	}

	// ── Items leaving and coming back ──────────────────────────────────

	@Test
	fun `compacted items are taken back and the compacted item counts`() {
		val run = Running()
		run.ledger.onInventoryChange("ROTTEN_FLESH", "Rotten Flesh", 160, 1_000L)
		// A Personal Compactor turns them into one enchanted item.
		assertEquals(-160L, run.ledger.onInventoryChange("ROTTEN_FLESH", "Rotten Flesh", -160, 30_000L))
		assertEquals(1L, run.ledger.onInventoryChange("ENCHANTED_ROTTEN_FLESH", "Enchanted Rotten Flesh", 1, 30_000L))
		assertEquals(0L, run.count("ROTTEN_FLESH"))
		assertEquals(1L, run.count("ENCHANTED_ROTTEN_FLESH"))
	}

	@Test
	fun `own items dropped and picked up again are no drop`() {
		val run = Running()
		// 5 arrows were there before the run.
		assertEquals(0L, run.ledger.onInventoryChange("ARROW", "Arrow", -5, 1_000L))
		assertEquals(0L, run.ledger.onInventoryChange("ARROW", "Arrow", 5, 2_000L))
		assertEquals(0L, run.count("ARROW"))
		// Once the return window is over a pickup is a drop again.
		run.ledger.onInventoryChange("ARROW", "Arrow", -1, 3_000L)
		assertEquals(1L, run.ledger.onInventoryChange("ARROW", "Arrow", 1, 3_001L + DropLedger.RETURN_MS))
	}

	@Test
	fun `items taken out of a sack are no drop`() {
		val run = Running()
		run.ledger.onInventoryChange("ENCHANTED_BONE", "Enchanted Bone", 64, 1_000L)
		assertEquals(64L, run.count("ENCHANTED_BONE"))
		assertEquals(-64L, run.ledger.onSackChange("Enchanted Bone", -64, 9_000L))
		assertEquals(0L, run.count("ENCHANTED_BONE"))
		// Using them later is no loss of loot either.
		assertEquals(0L, run.ledger.onInventoryChange("ENCHANTED_BONE", "Enchanted Bone", -64, 20_000L))
	}

	@Test
	fun `a sack removal does not retract a drop the chat announced`() {
		val run = Running()
		run.ledger.onChatDrop("Golden Powder", 1, 1_000L)
		run.ledger.onInventoryChange("GOLDEN_POWDER", "Golden Powder", 1, 1_200L)
		assertEquals(0L, run.ledger.onSackChange("Golden Powder", -1, 5_000L))
		assertEquals(1L, run.count("GOLDEN_POWDER"))
	}

	@Test
	fun `nothing counts without a run`() {
		val tally = ProfitTally()
		val ledger = DropLedger(tally)
		ledger.onChatDrop("Golden Powder", 1, 1_000L)
		assertTrue(tally.session.items.isEmpty())
		assertTrue(tally.lifetime.items.isEmpty())
	}
}
