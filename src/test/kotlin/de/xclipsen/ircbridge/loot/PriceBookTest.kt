package de.xclipsen.ircbridge.loot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PriceBookTest {
	/** Asks for [prices] (null = no price) at [nowMs] and answers right away. */
	private fun PriceBook.answer(nowMs: Long, vararg prices: Pair<String, MarketPrice?>, stale: Boolean = false) {
		for ((id, _) in prices) want(id, nowMs)
		complete(takeBatch(32), prices.mapNotNull { (id, price) -> price?.let { id to it } }.toMap(), stale, nowMs)
	}

	/** Whether [id] is queued for a lookup when wanted at [nowMs]. */
	private fun PriceBook.asks(id: String, nowMs: Long): Boolean {
		want(id, nowMs)
		return pendingCount > 0
	}

	@Test
	fun `both Bazaar sides, else the sell offer reference, else the lowest BIN`() {
		val book = PriceBook()
		book.answer(
			1_000L,
			"ENCHANTED_BONE" to MarketPrice(instantSell = 190.0, sellOffer = 205.0, sellReference = 210.0),
			"HEMOBOMB" to MarketPrice(sellReference = 210.0),
			"BABY_YETI;4" to MarketPrice(lowestBin = 1_200_000.0),
			"REVENANT_FALCHION" to null,
		)
		assertEquals(PriceQuote(190.0), book.quote("ENCHANTED_BONE", sellOffer = false, nowMs = 2_000L))
		assertEquals(PriceQuote(205.0), book.quote("ENCHANTED_BONE", sellOffer = true, nowMs = 2_000L))
		// Without buy orders the sell offers are only an approximation of an instant sell.
		assertEquals(PriceQuote(210.0, approximate = true), book.quote("HEMOBOMB", sellOffer = false, nowMs = 2_000L))
		assertEquals(PriceQuote(210.0), book.quote("HEMOBOMB", sellOffer = true, nowMs = 2_000L))
		assertEquals(PriceQuote(1_200_000.0), book.quote("BABY_YETI;4", sellOffer = false, nowMs = 2_000L))
		assertEquals(PriceQuote.UNPRICED, book.quote("REVENANT_FALCHION", sellOffer = false, nowMs = 2_000L))
	}

	@Test
	fun `a price is pending from the question to the answer`() {
		val book = PriceBook()
		assertEquals(PriceQuote.UNPRICED, book.quote("BONE", false, 0L))
		book.want("BONE", 0L)
		assertEquals(PriceQuote.PENDING, book.quote("BONE", false, 0L))
		val batch = book.takeBatch(32)
		assertEquals(PriceQuote.PENDING, book.quote("BONE", false, 0L))
		book.complete(batch, mapOf("BONE" to MarketPrice(instantSell = 3.0)), stale = false, nowMs = 1L)
		assertEquals(PriceQuote(3.0), book.quote("BONE", false, 1L))
	}

	@Test
	fun `known ids are not asked again until their time is up`() {
		fun book() = PriceBook(ttlMs = 1_000L, negativeTtlMs = 5_000L).also {
			it.answer(0L, "BONE" to MarketPrice(sellReference = 3.0), "NOTHING" to null)
		}
		assertFalse(book().asks("BONE", 999L))
		assertTrue(book().asks("BONE", 1_000L))
		assertFalse(book().asks("NOTHING", 4_999L))
		assertTrue(book().asks("NOTHING", 5_000L))
	}

	@Test
	fun `no price from an incomplete answer is asked again soon`() {
		val book = PriceBook(ttlMs = 1_000L, negativeTtlMs = 5_000L)
		book.answer(0L, "BABY_YETI;4" to null, stale = true)
		assertFalse(book.asks("BABY_YETI;4", 999L))
		assertTrue(book.asks("BABY_YETI;4", 1_000L))
	}

	@Test
	fun `a failed lookup backs off`() {
		val book = PriceBook(failureBackoffMs = 30_000L)
		book.want("BONE", 0L)
		book.complete(book.takeBatch(32), null, stale = false, nowMs = 0L)
		assertEquals(1L, book.failedLookups)
		assertEquals(PriceQuote.UNPRICED, book.quote("BONE", false, 1L))
		assertFalse(book.asks("BONE", 29_999L))
		assertTrue(book.asks("BONE", 30_000L))
	}

	@Test
	fun `a failed refresh keeps the old price`() {
		val book = PriceBook(ttlMs = 1_000L)
		book.answer(0L, "BONE" to MarketPrice(instantSell = 3.0))
		book.want("BONE", 1_500L)
		book.complete(book.takeBatch(32), null, stale = false, nowMs = 1_500L)
		assertEquals(PriceQuote(3.0), book.quote("BONE", false, 1_600L))
	}

	@Test
	fun `invalid ids are never sent and batches are bounded`() {
		val book = PriceBook(maxPending = 3)
		for (id in listOf("bad id", "A".repeat(97), "BABY_YETI;")) assertFalse(book.asks(id, 0L), id)
		for (id in listOf("A", "B", "C", "D")) book.want(id, 0L)
		assertEquals(3, book.pendingCount)
		assertEquals(listOf("A", "B"), book.takeBatch(2))
		assertEquals(listOf("C"), book.takeBatch(2))
		assertEquals(3, book.inFlightCount)
	}

	@Test
	fun `stale or old answers are not live`() {
		val book = PriceBook(ttlMs = 1_000L, maxAgeMs = 10_000L)
		book.answer(0L, "BONE" to MarketPrice(sellOffer = 3.0), stale = true)
		assertFalse(book.quote("BONE", true, 1L).live)
		book.answer(1_000L, "BONE" to MarketPrice(sellOffer = 3.0))
		assertTrue(book.quote("BONE", true, 2_000L).live)
		assertFalse(book.quote("BONE", true, 4_000L).live)
		assertEquals(PriceQuote.UNPRICED, book.quote("BONE", true, 11_001L))
	}
}
