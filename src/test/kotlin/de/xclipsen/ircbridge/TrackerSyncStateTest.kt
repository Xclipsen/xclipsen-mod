package de.xclipsen.ircbridge

import com.google.gson.Gson
import com.google.gson.JsonParser
import de.xclipsen.ircbridge.hideonleaf.HideonleafProfitTotals
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackerSyncStateTest {
	private var nextId = 0

	private fun state(file: TrackerSyncFile? = null) = TrackerSyncState(file) { "request-${nextId++}" }

	private fun signedState(file: TrackerSyncFile? = null) = TrackerSyncState(file, movable = { !it.startsWith("kill:") }) { "request-${nextId++}" }

	private fun counts(vararg counters: Pair<String, Double>, items: Map<String, Long> = emptyMap()) = TrackerCounts().also {
		it.counters.putAll(counters)
		it.items.putAll(items)
	}

	@Test
	fun `commits book only the growth since the last commit`() {
		val sync = state()
		assertTrue(sync.commit(counts("kills" to 2.0, items = mapOf("Book" to 1L))))
		assertFalse(sync.commit(counts("kills" to 2.0, items = mapOf("Book" to 1L))))
		assertTrue(sync.commit(counts("kills" to 5.0, items = mapOf("Book" to 1L, "Bottle" to 3L))))

		// Never sent yet, so the growth is merged into one increment.
		assertEquals(1, sync.pending.size)
		assertEquals(5.0, sync.pending[0].counts.counter("kills"))
		assertEquals(mapOf("Book" to 1L, "Bottle" to 3L), sync.pending[0].counts.items)
	}

	@Test
	fun `an item taken back or filed under another id shrinks only where the kind allows it`() {
		val moved = counts("coins" to 5.0, items = mapOf("NEW_ID" to 3L))
		val plain = state()
		plain.commit(counts("coins" to 5.0, items = mapOf("OLD_ID" to 3L)))
		plain.commit(moved)
		assertEquals(mapOf("OLD_ID" to 3L, "NEW_ID" to 3L), plain.projected().items)

		val signed = signedState()
		signed.adopt(4L, counts("coins" to 5.0, items = mapOf("OLD_ID" to 3L)))
		assertTrue(signed.commit(moved))
		assertEquals(mapOf("NEW_ID" to 3L, "OLD_ID" to -3L), signed.pending.single().counts.items)
		assertEquals(mapOf("NEW_ID" to 3L), signed.projected().items)
		assertFalse(signed.commit(moved))

		// The cache file keeps the negative amount.
		val file = Gson().fromJson(Gson().toJson(signed.toFile()), TrackerSyncFile::class.java)
		assertEquals(mapOf("NEW_ID" to 3L), signedState(file).projected().items)
	}

	@Test
	fun `after a reset elsewhere a pending move brings nothing back`() {
		val sync = signedState()
		sync.adopt(4L, counts("coins" to 5.0, items = mapOf("OLD_ID" to 5L)))
		sync.commit(counts("coins" to 7.0, items = mapOf("NEW_ID" to 5L, "BONE" to 1L)))
		val sent = sync.nextToSend(0L)!!.requestId

		// Reset there, then two of the old item dropped again.
		val lifetime = sync.onConflict(6L, counts("coins" to 1.0, items = mapOf("OLD_ID" to 2L)))
		assertEquals(3.0, lifetime.counter("coins"))
		assertEquals(3L, lifetime.items.values.sum(), "two moved, one new")
		assertEquals(0L, lifetime.item("OLD_ID"))
		assertTrue(sync.nextToSend(0L)!!.requestId != sent, "another payload needs another id")
	}

	@Test
	fun `a move waiting over a restart is cut, too, and kills never are`() {
		val before = signedState()
		before.adopt(4L, counts(items = mapOf("rift:VIBE" to 3L)))
		before.commit(counts(items = mapOf("kill:Ghoul" to 50L, "BONE" to 2L, "VIBE" to 3L)))

		val after = signedState(before.toFile())
		assertEquals(mapOf("kill:Ghoul" to 50L, "BONE" to 2L), after.adopt(6L, TrackerCounts()).items)
	}

	@Test
	fun `a conflict without a reset sends the same mutation again`() {
		val sync = signedState()
		sync.adopt(4L, counts(items = mapOf("OLD_ID" to 5L)))
		sync.commit(counts(items = mapOf("NEW_ID" to 5L)))
		val sent = sync.nextToSend(0L)!!.requestId
		assertEquals(mapOf("OLD_ID" to 1L, "NEW_ID" to 5L), sync.onConflict(5L, counts(items = mapOf("OLD_ID" to 6L))).items)
		assertEquals(sent, sync.nextToSend(0L)?.requestId)
	}

	@Test
	fun `nothing is sent before the backend answered once`() {
		val sync = state()
		sync.commit(counts("kills" to 1.0))
		assertNull(sync.nextToSend(0L))
		sync.adopt(0L, TrackerCounts())
		assertEquals("request-0", sync.nextToSend(0L)?.requestId)
		assertNull(sync.nextToSend(0L), "one mutation at a time")
	}

	@Test
	fun `a sent increment is never changed, new growth gets its own`() {
		val sync = state()
		sync.adopt(0L, TrackerCounts())
		sync.commit(counts("kills" to 1.0))
		val head = sync.nextToSend(0L)!!
		sync.commit(counts("kills" to 3.0))

		assertEquals(2, sync.pending.size)
		assertEquals(1.0, head.counts.counter("kills"))
		assertEquals(2.0, sync.pending[1].counts.counter("kills"))
	}

	@Test
	fun `adopting another device's record keeps the unsent counts on top`() {
		val sync = state()
		sync.adopt(3L, counts("kills" to 10.0))
		sync.commit(counts("kills" to 12.0))

		// Another device added 5 kills; this one still owes its 2.
		val shown = sync.adopt(4L, counts("kills" to 15.0))
		assertEquals(17.0, shown.counter("kills"))
		assertEquals(4L, sync.revision)
	}

	@Test
	fun `an applied head is dropped and the answer becomes the record`() {
		val sync = state()
		sync.adopt(0L, TrackerCounts())
		sync.commit(counts("kills" to 2.0))
		val head = sync.nextToSend(0L)!!
		val shown = sync.onApplied(head.requestId, 1L, counts("kills" to 2.0), 0L)

		assertTrue(sync.pending.isEmpty())
		assertNull(sync.sending)
		assertEquals(2.0, shown.counter("kills"))
		assertFalse(sync.commit(counts("kills" to 2.0)))
	}

	@Test
	fun `an answered mutation pauses the next one while the tracker keeps counting`() {
		val sync = state()
		val interval = TrackerSyncState.SEND_INTERVAL_MS
		sync.adopt(0L, TrackerCounts())
		sync.commit(counts("activeMs" to 1_000.0))
		val head = sync.nextToSend(0L)!!
		sync.onApplied(head.requestId, 1L, counts("activeMs" to 1_000.0), 5_000L)
		// A running bot books its time again with every answer.
		sync.commit(counts("activeMs" to 1_200.0))
		sync.commit(counts("activeMs" to 1_500.0))

		assertNull(sync.nextToSend(5_000L + interval - 1))
		assertEquals(1, sync.pending.size, "growth during the pause stays one increment")
		assertEquals(500.0, sync.nextToSend(5_000L + interval)?.counts?.counter("activeMs"))
	}

	@Test
	fun `a refused mutation pauses the next one too`() {
		val sync = state()
		sync.adopt(0L, TrackerCounts())
		sync.commit(counts("kills" to 1.0))
		val head = sync.nextToSend(0L)!!
		sync.commit(counts("kills" to 2.0))
		sync.onRejected(head.requestId, 5_000L)

		assertNull(sync.nextToSend(5_000L))
		assertEquals(1.0, sync.nextToSend(5_000L + TrackerSyncState.SEND_INTERVAL_MS)?.counts?.counter("kills"))
	}

	@Test
	fun `a reset skips the pause and a clock set back does not stretch it`() {
		val sync = state()
		sync.adopt(0L, TrackerCounts())
		sync.commit(counts("kills" to 1.0))
		sync.onApplied(sync.nextToSend(0L)!!.requestId, 1L, counts("kills" to 1.0), 10_000_000L)
		sync.reset()
		assertTrue(sync.nextToSend(10_000_000L)!!.reset)
		sync.onApplied(sync.pending[0].requestId, 2L, TrackerCounts(), 10_000_000L)

		sync.commit(counts("kills" to 1.0))
		assertNull(sync.nextToSend(10_000_000L))
		// Clock set back by an hour: the pause would otherwise last an hour and a minute.
		assertEquals(1.0, sync.nextToSend(10_000_000L - 3_600_000L)?.counts?.counter("kills"))
	}

	@Test
	fun `a revision mismatch re-bases and retries the same request`() {
		val sync = state()
		sync.adopt(0L, TrackerCounts())
		sync.commit(counts("kills" to 2.0))
		val head = sync.nextToSend(0L)!!
		sync.onRetry()
		sync.adopt(1L, counts("kills" to 7.0))

		val retry = sync.nextToSend(0L)!!
		assertEquals(head.requestId, retry.requestId)
		assertEquals(1L, sync.revision)
		assertEquals(9.0, sync.projected().counter("kills"))
	}

	@Test
	fun `a reset drops unsent increments but keeps one that may have been applied`() {
		val sync = state()
		sync.adopt(0L, counts("kills" to 4.0))
		sync.commit(counts("kills" to 5.0))
		sync.nextToSend(0L)
		sync.onRetry() // no answer: it may have been applied
		sync.commit(counts("kills" to 8.0))
		sync.reset()

		assertEquals(listOf(false, true), sync.pending.map { it.reset })
		assertTrue(sync.projected().isEmpty())
		assertTrue(sync.commit(counts("kills" to 1.0)))
		assertEquals(1.0, sync.projected().counter("kills"))
	}

	@Test
	fun `the cache file round trips with its pending mutations`() {
		val sync = state()
		sync.adopt(2L, counts("kills" to 1.0))
		sync.commit(counts("kills" to 4.0, items = mapOf("Book" to 2L)))
		sync.nextToSend(0L)

		val reloaded = state(sync.toFile())
		assertEquals(2L, reloaded.revision)
		assertEquals(1, reloaded.pending.size)
		assertTrue(reloaded.pending[0].attempted)
		assertFalse(reloaded.fetched)
		assertEquals(4.0, reloaded.projected().counter("kills"))
		assertEquals(2L, reloaded.projected().item("Book"))
	}

	@Test
	fun `counts are kept within the backend's bounds`() {
		val clean = TrackerCounts().also {
			it.counters["kills"] = 1.0
			it.counters["Bad Key"] = 1.0
			it.counters["negative"] = -1.0
			it.counters["huge"] = 1e16
			it.counters["nan"] = Double.NaN
			it.items["  Book\u0007 "] = 2L
			it.items[""] = 1L
			it.items["x".repeat(97)] = 1L
			it.items["Bottle"] = -3L
		}.sanitized()
		assertEquals(mapOf("kills" to 1.0), clean.counters)
		assertEquals(mapOf("Book" to 2L), clean.items)
	}

	@Test
	fun `a growth with many items is split into mutations the backend accepts`() {
		val sync = state()
		val items = (1..600).associate { "Item $it" to 1L }
		sync.commit(counts("kills" to 1.0, items = items))
		assertEquals(listOf(256, 256, 88), sync.pending.map { it.counts.items.size })
		assertEquals(1.0, sync.projected().counter("kills"))
		assertEquals(600, sync.projected().items.size)
	}

	@Test
	fun `mutation requests serialize to the backend's shape`() {
		val increment = BackendTrackerMutationRequest().also {
			it.requestId = "request-1"
			it.expectedRevision = 4
			it.mutation = BackendTrackerIncrementMutation().also { mutation ->
				mutation.counters = mapOf("kills" to 2.0)
				mutation.items = mapOf("Book" to 1L)
			}
		}
		assertEquals(
			JsonParser.parseString("""{"requestId":"request-1","expectedRevision":4,"mutation":{"type":"increment","counters":{"kills":2.0},"items":{"Book":1}}}"""),
			JsonParser.parseString(Gson().toJson(increment)),
		)
		val reset = BackendTrackerMutationRequest().also { it.requestId = "request-2" }
		assertEquals(
			JsonParser.parseString("""{"requestId":"request-2","expectedRevision":0,"mutation":{"type":"reset"}}"""),
			JsonParser.parseString(Gson().toJson(reset)),
		)
	}

	@Test
	fun `tracker totals map to counts and back`() {
		val experiments = ExperimentsProfitTotals().also {
			it.superpairs = 3
			it.chronomatron = 1
			it.enchantingXp = 400_000
			it.coinsSpent = 1234.5
			it.bitsSpent = 250
			it.bonusCharges = 1
			it.drops["Butcher VI"] = 2
		}
		val experimentsBack = ExperimentsProfitTotals.fromCounts(experiments.toCounts())
		assertEquals(experiments.toCounts().counters, experimentsBack.toCounts().counters)
		assertEquals(mapOf("Butcher VI" to 2L), experimentsBack.drops)

		val macro = HideonleafProfitTotals().also {
			it.shards = 40
			it.kills = 12
			it.hits = 3
			it.huntingXp = 1520.5
			it.activeMs = 3_600_000
			it.runs = 2
		}
		assertEquals(macro.toCounts().counters, HideonleafProfitTotals.fromCounts(macro.toCounts()).toCounts().counters)
	}
}
