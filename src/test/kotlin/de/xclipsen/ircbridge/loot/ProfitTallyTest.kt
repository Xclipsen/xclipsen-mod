package de.xclipsen.ircbridge.loot

import com.google.gson.GsonBuilder
import de.xclipsen.ircbridge.TrackerFileStore
import org.slf4j.LoggerFactory
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfitTallyTest {
	private val minute = 60_000L
	private val hour = 3_600_000L
	private val gson = GsonBuilder().setPrettyPrinting().create()
	private val logger = LoggerFactory.getLogger(ProfitTallyTest::class.java)
	private val store = TrackerFileStore(LootFile::class.java, logger, "loot-test-save", "test")

	// ── Scopes and time ────────────────────────────────────────────────

	@Test
	fun `what a bot spends is booked like coins, bounded, and only while a run counts`() {
		val tally = ProfitTally()
		assertFalse(tally.addCosts(50_000.0, 0L))
		tally.start("hub", "Hub", 0L)
		assertTrue(tally.addCosts(50_000.0, minute))
		assertFalse(tally.addCosts(Double.NaN, minute))
		assertFalse(tally.addCosts(-1.0, minute))
		for (totals in listOf(tally.session, assertNotNull(tally.place("hub")).totals, tally.lifetime)) assertEquals(50_000.0, totals.costs)
		assertEquals(0.0, LootTotals().also { it.costs = Double.POSITIVE_INFINITY }.sanitized().costs)
	}

	@Test
	fun `a run books into the session, its place and the lifetime`() {
		val tally = ProfitTally()
		assertTrue(tally.start("hub", "Hub", 0L))
		assertFalse(tally.start("hub", "Hub", 1L))
		tally.countKill("Golden Ghoul", minute)
		tally.addCoins(1_500.0, minute)
		tally.addItem("GOLDEN_POWDER", "Golden Powder", 2, minute)
		tally.stop(30 * minute)
		for (totals in listOf(tally.session, assertNotNull(tally.place("hub")).totals, tally.lifetime)) {
			assertEquals(1L, totals.kills["Golden Ghoul"])
			assertEquals(1_500.0, totals.coins)
			assertEquals(2L, totals.items["GOLDEN_POWDER"]?.count)
			assertEquals(30 * minute, totals.activeMs)
			assertEquals(1L, totals.runs)
		}
	}

	@Test
	fun `the next run starts with nothing, the session goes on`() {
		val tally = ProfitTally()
		tally.start("hub", "Hub", 0L)
		tally.countKill("Golden Ghoul", minute)
		tally.addItem("GOLDEN_POWDER", "Golden Powder", 2, minute)
		tally.stop(5 * minute)
		assertEquals(2L, tally.totals(LootScope.Run)?.items?.get("GOLDEN_POWDER")?.count)

		tally.start("hub", "Hub", 90 * minute)
		tally.addCoins(100.0, 91 * minute)
		val run = assertNotNull(tally.totals(LootScope.Run))
		assertEquals(listOf(0L, 0, 100.0, 1L), listOf(run.totalKills, run.items.size, run.coins, run.runs))
		assertEquals(1L, tally.session.totalKills)
	}

	@Test
	fun `stopped time does not count and rates use running time only`() {
		val tally = ProfitTally()
		tally.start("a", "A", 0L)
		repeat(30) { tally.countKill("Crypt Ghoul", 10 * minute) }
		tally.stop(30 * minute)
		tally.start("a", "A", 90 * minute)
		repeat(30) { tally.countKill("Crypt Ghoul", 100 * minute) }
		val active = tally.activeMs(LootScope.Session, 120 * minute)
		assertEquals(hour, active)
		assertEquals(60.0, assertNotNull(ProfitMath.perHour(tally.session.totalKills.toDouble(), active)), 1e-9)
		assertEquals(2L, tally.session.runs)
	}

	@Test
	fun `each place keeps its own time and totals`() {
		val tally = ProfitTally()
		tally.start("hub", "Hub", 0L)
		tally.countKill("Crypt Ghoul", minute)
		tally.stop(10 * minute)
		tally.start("crimson_isle", "Crimson Isle", 20 * minute)
		tally.countKill("Golden Ghoul", 21 * minute)
		assertEquals(10 * minute, tally.activeMs(LootScope.Place("hub"), 25 * minute))
		assertEquals(5 * minute, tally.activeMs(LootScope.Place("crimson_isle"), 25 * minute))
		assertEquals(15 * minute, tally.activeMs(LootScope.Lifetime, 25 * minute))
		assertEquals<Map<String, Long>?>(mapOf("Crypt Ghoul" to 1L), tally.place("hub")?.totals?.kills)
		assertEquals<Map<String, Long>?>(mapOf("Golden Ghoul" to 1L), tally.place("crimson_isle")?.totals?.kills)
		assertEquals(2L, tally.lifetime.totalKills)
		assertEquals(0L, tally.activeMs(LootScope.Place("nowhere"), 25 * minute))
	}

	@Test
	fun `events count while running and shortly after a stop only`() {
		val tally = ProfitTally()
		assertFalse(tally.countKill("Mob", 1_000L))
		assertFalse(tally.addCoins(5.0, 1_000L))
		tally.start("a", "A", 2_000L)
		tally.stop(4_000L)
		assertTrue(tally.addCoins(5.0, 4_000L + ActiveClock.LATE_GRACE_MS))
		assertFalse(tally.addCoins(5.0, 4_001L + ActiveClock.LATE_GRACE_MS))
		tally.addItem("BONE", "Bone", 1, 4_001L + ActiveClock.LATE_GRACE_MS)
		assertEquals(5.0, tally.session.coins)
		assertTrue(tally.session.items.isEmpty())
	}

	@Test
	fun `resets clear one scope and a running run goes on`() {
		val tally = ProfitTally()
		tally.start("a", "A", 0L)
		tally.countKill("Mob", minute)
		tally.reset(LootScope.Session, 10 * minute)
		assertEquals(0L, tally.session.totalKills)
		assertEquals(1L, tally.session.runs)
		assertEquals(1L, tally.lifetime.totalKills)
		assertEquals(5 * minute, tally.activeMs(LootScope.Session, 15 * minute))
		assertEquals(15 * minute, tally.activeMs(LootScope.Lifetime, 15 * minute))
		tally.reset(LootScope.Place("a"), 15 * minute)
		assertEquals(0L, tally.place("a")?.totals?.totalKills)
		assertEquals(1L, tally.lifetime.totalKills)
		tally.reset(LootScope.Lifetime, 15 * minute)
		assertEquals(0L, tally.lifetime.totalKills)
		assertEquals(1L, tally.lifetime.runs)
	}

	@Test
	fun `a session reset after a stop ends the late grace`() {
		val tally = ProfitTally()
		tally.start("a", "A", 0L)
		tally.stop(1_000L)
		tally.reset(LootScope.Session, 2_000L)
		assertFalse(tally.countKill("Mob", 3_000L))
	}

	@Test
	fun `labels and places are bounded`() {
		val tally = ProfitTally(maxPlaces = 2)
		tally.start("a", "A", 0L)
		repeat(LootTotals.MAX_LABELS + 5) { tally.countKill("Mob $it", 1L) }
		assertEquals(LootTotals.MAX_LABELS + 1, tally.session.kills.size)
		assertEquals(5L, tally.session.kills[LootTotals.OTHER_LABEL])
		tally.stop(2L)
		tally.start("b", "B", 3L)
		tally.stop(4L)
		tally.start("c", "C", 5L)
		assertNull(tally.place("a"))
		assertNotNull(tally.place("b"))
		assertNotNull(tally.place("c"))
	}

	@Test
	fun `place ids are stored bounded and without odd characters`() {
		assertEquals("crimson_isle", LootScope.placeId(" crimson isle "))
		assertEquals("a.b:c-d", LootScope.placeId("a.b:c-d"))
		assertEquals(64, LootScope.placeId("x".repeat(80))?.length)
		assertNull(LootScope.placeId(" §§ "))
	}

	// ── The Rift ───────────────────────────────────────────────────────

	@Test
	fun `Motes are counted next to the coins and never added to them`() {
		val tally = ProfitTally()
		assertFalse(tally.addMotes(200.0, 0L))
		tally.start("the_rift", "The Rift", 0L)
		assertTrue(tally.addMotes(200.0, minute))
		assertFalse(tally.addMotes(Double.NaN, minute))
		assertFalse(tally.addMotes(-1.0, minute))
		for (totals in listOf(tally.session, assertNotNull(tally.place("the_rift")).totals, tally.lifetime)) {
			assertEquals(200.0, totals.motes)
			assertEquals(0.0, totals.coins)
		}
		assertEquals(0.0, LootTotals().also { it.motes = Double.POSITIVE_INFINITY }.sanitized().motes)
	}

	@Test
	fun `an item is a Rift item until it also drops outside`() {
		val tally = ProfitTally()
		tally.start("the_rift", "The Rift", 0L)
		tally.inRift = true
		tally.addItem("HEMOVIBE", "Hemovibe", 2, minute)
		tally.addItem("BONE", "Bone", 1, minute)
		assertEquals(true, tally.session.items["HEMOVIBE"]?.rift)
		tally.stop(2 * minute)
		tally.inRift = false
		tally.start("hub", "Hub", 3 * minute)
		tally.addItem("BONE", "Bone", 1, 4 * minute)
		assertEquals(false, tally.session.items["BONE"]?.rift)
		assertEquals(false, tally.lifetime.items["BONE"]?.rift)
		assertEquals(true, tally.place("the_rift")?.totals?.items?.get("BONE")?.rift)
		assertEquals(true, tally.lifetime.sanitized().items["HEMOVIBE"]?.rift)
	}

	// ── Persistence ────────────────────────────────────────────────────

	@Test
	fun `the place and lifetime tallies survive a save and load`() {
		val tally = ProfitTally()
		tally.start("hub", "Hub", 0L)
		tally.countKill("Golden Ghoul", minute)
		tally.addCoins(12_345.5, minute)
		tally.addItem("ENCHANTMENT_SMITE_6", "Enchanted Book", 1, minute)
		tally.stop(20 * minute)

		val directory = Files.createTempDirectory("loot-test")
		val path = directory.resolve("loot").resolve("00000000-0000-0000-0000-000000000001.mobkilling.json")
		store.save(path, LootFiles.toFile(tally), sync = true)
		assertEquals(gson.toJson(LootFiles.toFile(tally)), Files.readString(path))
		val loaded = assertNotNull(store.load(path))

		val restored = ProfitTally()
		LootFiles.adopt(loaded, restored, 30 * minute)
		assertEquals(1L, restored.lifetime.kills["Golden Ghoul"])
		assertEquals(12_345.5, restored.lifetime.coins)
		assertEquals("Enchanted Book", restored.lifetime.items["ENCHANTMENT_SMITE_6"]?.name)
		assertEquals(20 * minute, restored.lifetime.activeMs)
		val place = assertNotNull(restored.place("hub"))
		assertEquals("Hub", place.name)
		assertEquals(1L, place.totals.items["ENCHANTMENT_SMITE_6"]?.count)
		assertEquals(0L, restored.session.totalKills)
	}

	@Test
	fun `broken files are kept aside and start from zero`() {
		val directory = Files.createTempDirectory("loot-test")
		val path = directory.resolve("broken.json")
		Files.writeString(path, "{ not json")
		assertNull(store.load(path))
		assertTrue(Files.exists(directory.resolve("broken.json.broken")))
		val tally = ProfitTally()
		LootFiles.adopt(null, tally, 0L)
		assertEquals(0L, tally.lifetime.totalKills)
	}

	@Test
	fun `hand-edited files are sanitized`() {
		val json = """
			{"version":1,
			 "lifetime":{"activeMs":-5,"coins":"NaN","kills":{"Golden Ghoul":3,"":4,"Bad":-1,"Null":null},
			             "items":{"GOLDEN_POWDER":{"name":"§6Golden Powder","count":2},"bad id":{"name":"x","count":1},"ZERO":{"count":0},"NULL":null}},
			 "places":{"hub":{"name":"Hub","totals":null},"bad place!":{"name":"x"}}}
		""".trimIndent()
		val tally = ProfitTally()
		LootFiles.adopt(gson.fromJson(json, LootFile::class.java), tally, 0L)
		assertEquals(0L, tally.lifetime.activeMs)
		assertEquals(0.0, tally.lifetime.coins)
		assertEquals<Map<String, Long>>(mapOf("Golden Ghoul" to 3L), tally.lifetime.kills)
		assertEquals(setOf("GOLDEN_POWDER"), tally.lifetime.items.keys)
		assertEquals("Golden Powder", tally.lifetime.items["GOLDEN_POWDER"]?.name)
		assertNotNull(tally.place("hub"))
		assertEquals(1, tally.placeList().size)
	}
}
