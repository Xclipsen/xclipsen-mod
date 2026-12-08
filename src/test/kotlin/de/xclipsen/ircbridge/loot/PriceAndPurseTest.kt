package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.ItemPrice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PriceAndPurseTest {
	private fun listPrice(sell: Double, buy: Double) = ItemPrice().also {
		it.sellPrice = sell
		it.buyPrice = buy
	}

	// ── Price selection ────────────────────────────────────────────────

	@Test
	fun `the Bazaar list gives both sides and the fallback before it arrives`() {
		val book = PriceBook()
		val fallback = book.quote("SHARD_HIDEONLEAF", sellOffer = false, nowMs = 0L)
		assertEquals(PriceSource.FALLBACK, fallback.source)
		assertEquals(39_279.0, fallback.perUnit)
		assertFalse(fallback.live)
		book.applyList(mapOf("Hideonleaf Shards" to listPrice(sell = 40_000.0, buy = 42_500.0)), nowMs = 1L)
		assertEquals(PriceQuote(40_000.0, PriceSource.BAZAAR), book.quote("SHARD_HIDEONLEAF", sellOffer = false, nowMs = 2L))
		assertEquals(PriceQuote(42_500.0, PriceSource.BAZAAR), book.quote("SHARD_HIDEONLEAF", sellOffer = true, nowMs = 2L))
		// The shard tracker and the macro HUD read the same list by name.
		assertEquals(40_000.0, book.instantSellByName("Hideonleaf Shards"))
		assertEquals(42_500.0, book.byName("Hideonleaf Shards", sellOffer = true)?.perUnit)
		assertEquals(581_247.0, book.byName("Hideonbox Shards", sellOffer = true)?.perUnit)
		assertNull(book.byName("Unknown Shards", sellOffer = false))
		assertTrue(book.knowsName("Hideonring Shards"))
	}

	@Test
	fun `lookups give the Bazaar reference first, else the lowest BIN`() {
		val book = PriceBook()
		assertTrue(book.want("ENCHANTED_BONE", 0L))
		assertTrue(book.want("SMITE;6", 0L))
		assertTrue(book.want("REVENANT_FALCHION", 0L))
		assertTrue(book.quote("SMITE;6", sellOffer = false, nowMs = 0L).pending)
		val batch = book.takeBatch(32)
		assertEquals(listOf("ENCHANTED_BONE", "SMITE;6", "REVENANT_FALCHION"), batch)
		assertTrue(book.quote("SMITE;6", sellOffer = false, nowMs = 0L).pending)
		book.complete(
			batch,
			mapOf(
				"ENCHANTED_BONE" to AuctionQuote(lowestBin = null, bazaarSellReference = 210.0),
				"SMITE;6" to AuctionQuote(lowestBin = 1_200_000.0, bazaarSellReference = null),
				"REVENANT_FALCHION" to AuctionQuote(lowestBin = null, bazaarSellReference = null),
			),
			stale = false,
			nowMs = 1_000L,
		)
		// Sell Offer asked: the reference is that side. Instant Sell asked: only an approximation.
		assertEquals(PriceQuote(210.0, PriceSource.BAZAAR, live = true, approximate = false), book.quote("ENCHANTED_BONE", true, 2_000L))
		assertEquals(PriceQuote(210.0, PriceSource.BAZAAR, live = true, approximate = true), book.quote("ENCHANTED_BONE", false, 2_000L))
		assertEquals(PriceQuote(1_200_000.0, PriceSource.AUCTION_BIN), book.quote("SMITE;6", false, 2_000L))
		assertEquals(PriceQuote.UNPRICED, book.quote("REVENANT_FALCHION", false, 2_000L))
		assertEquals(1, book.unpricedCount)
	}

	@Test
	fun `known ids are not asked again until their time is up`() {
		val book = PriceBook(ttlMs = 1_000L, negativeTtlMs = 5_000L)
		book.want("BONE", 0L)
		book.want("NOTHING", 0L)
		book.complete(book.takeBatch(32), mapOf("BONE" to AuctionQuote(null, 3.0)), stale = false, nowMs = 0L)
		assertFalse(book.want("BONE", 500L))
		assertFalse(book.want("NOTHING", 4_000L))
		assertTrue(book.want("BONE", 1_000L))
		assertTrue(book.want("NOTHING", 5_000L))
	}

	@Test
	fun `a failed lookup backs off`() {
		val book = PriceBook(failureBackoffMs = 30_000L)
		book.want("BONE", 0L)
		book.complete(book.takeBatch(32), null, stale = false, nowMs = 0L)
		assertEquals(PriceQuote.UNPRICED, book.quote("BONE", false, 1L))
		assertFalse(book.want("BONE", 29_999L))
		assertTrue(book.want("BONE", 30_000L))
		assertEquals(1L, book.failedLookups)
	}

	@Test
	fun `invalid ids are never sent and batches are bounded`() {
		val book = PriceBook(maxPending = 3)
		assertFalse(book.want("bad id", 0L))
		assertFalse(book.want("A".repeat(97), 0L))
		assertFalse(book.want("SHARD_HIDEONLEAF;", 0L))
		for (id in listOf("A", "B", "C", "D")) book.want(id, 0L)
		assertEquals(3, book.pendingCount)
		assertEquals(listOf("A", "B"), book.takeBatch(2))
		assertEquals(listOf("C"), book.takeBatch(2))
	}

	@Test
	fun `stale or old answers are not live`() {
		val book = PriceBook(ttlMs = 1_000L, maxAgeMs = 10_000L)
		book.want("BONE", 0L)
		book.complete(book.takeBatch(32), mapOf("BONE" to AuctionQuote(null, 3.0)), stale = true, nowMs = 0L)
		assertFalse(book.quote("BONE", true, 1L).live)
		book.want("BONE", 1_000L)
		book.complete(book.takeBatch(32), mapOf("BONE" to AuctionQuote(null, 3.0)), stale = false, nowMs = 1_000L)
		assertTrue(book.quote("BONE", true, 2_000L).live)
		assertFalse(book.quote("BONE", true, 4_000L).live)
		assertEquals(PriceQuote.UNPRICED, book.quote("BONE", true, 11_001L))
	}

	// ── Purse ──────────────────────────────────────────────────────────

	@Test
	fun `the first reading is the baseline and gains count`() {
		val purse = PurseWatcher()
		assertEquals(PurseWatcher.Outcome.BASELINE, purse.read(1_000.0, 0L, false, 0L).outcome)
		assertEquals(PurseWatcher.Reading(PurseWatcher.Outcome.GAIN, 250.5), purse.read(1_250.5, 500L, false, 0L))
		assertEquals(PurseWatcher.Outcome.NONE, purse.read(1_250.5, 1_000L, false, 0L).outcome)
	}

	@Test
	fun `spending, screens and jumps never count`() {
		val purse = PurseWatcher(maxGain = 1_000_000.0, screenQuietMs = 3_000L)
		purse.read(10_000.0, 0L, false, 0L)
		assertEquals(PurseWatcher.Outcome.SPENT, purse.read(5_000.0, 500L, false, 0L).outcome)
		// Selling to an NPC: the shop is open, and for a moment after it closed.
		assertEquals(PurseWatcher.Outcome.SCREEN, purse.read(6_000.0, 1_000L, true, 1_000L).outcome)
		assertEquals(PurseWatcher.Outcome.SCREEN, purse.read(7_000.0, 3_500L, false, 1_000L).outcome)
		assertEquals(PurseWatcher.Outcome.GAIN, purse.read(7_100.0, 4_000L, false, 1_000L).outcome)
		// A 15M dice roll.
		assertEquals(PurseWatcher.Outcome.JUMP, purse.read(15_007_100.0, 4_500L, false, 1_000L).outcome)
		// The baseline followed every reading.
		assertEquals(PurseWatcher.Reading(PurseWatcher.Outcome.GAIN, 10.0), purse.read(15_007_110.0, 5_000L, false, 1_000L))
	}

	@Test
	fun `a long missing purse line starts a new baseline`() {
		val purse = PurseWatcher()
		purse.read(1_000.0, 0L, false, 0L)
		assertEquals(PurseWatcher.Outcome.NONE, purse.read(null, 1_000L, false, 0L).outcome)
		assertEquals(PurseWatcher.Outcome.GAIN, purse.read(1_100.0, 2_000L, false, 0L).outcome)
		purse.read(null, 8_000L, false, 0L)
		assertEquals(PurseWatcher.Outcome.BASELINE, purse.read(90_000.0, 8_500L, false, 0L).outcome)
	}
}
