package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.travel.FakeWarpMemory
import de.xclipsen.ircbridge.automation.travel.FakeWarpWorld
import de.xclipsen.ircbridge.automation.travel.IslandTrip
import de.xclipsen.ircbridge.automation.travel.ServerRestart
import de.xclipsen.ircbridge.automation.travel.WarpLimits
import de.xclipsen.ircbridge.automation.travel.Warps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which islands a run goes to, with the real list of souls and warps. */
class IslandOrderTest {
	private val status = HashMap<IslandType, IslandSouls>()
	private val fake = FakeWarpMemory()
	private val world = FakeWarpWorld().apply { island = IslandType.HUB }
	private val trip = IslandTrip(world, fake.memory, WarpLimits(), ServerRestart({ -1 }))
	private var isWorkshopOpen = true
	private val order = IslandOrder({ status[it] ?: missing(it, 0) }, { trip.blocker(it, world.now) }, { isWorkshopOpen })

	private fun missing(island: IslandType, count: Int, which: (FairySoul) -> Boolean = { true }): IslandSouls {
		val missing = FairySouls.on(island).filter(which).take(count)
		return IslandSouls(FairySouls.on(island) - missing.toSet(), missing, emptyList(), missing.size)
	}

	private fun plan(here: IslandType? = IslandType.HUB) = order.plan(FairySouls.islands, here)

	private fun lock(vararg ids: String) = ids.forEach { fake.memory.lock(assertNotNull(Warps.byName(it)), world.now) }

	@Test
	fun `the island it is on comes first, full ones not at all`() {
		status[IslandType.HUB] = missing(IslandType.HUB, 1)
		status[IslandType.THE_END] = missing(IslandType.THE_END, 12)
		status[IslandType.GALATEA] = missing(IslandType.GALATEA, 2)
		assertEquals(listOf(IslandType.HUB, IslandType.THE_END, IslandType.GALATEA), plan().stops.map { it.island })
		assertNull(plan().stops.first().entry)
		assertEquals(listOf(IslandType.THE_END, IslandType.GALATEA, IslandType.HUB), plan(IslandType.GARDEN).stops.map { it.island })
		assertTrue(plan().skipped.isEmpty())
	}

	@Test
	fun `where nobody can say which souls are missing comes last`() {
		val hub = FairySouls.on(IslandType.HUB)
		status[IslandType.HUB] = IslandSouls(hub.drop(13), emptyList(), hub.take(13), 1)
		status[IslandType.GALATEA] = missing(IslandType.GALATEA, 1)
		status[IslandType.THE_END] = missing(IslandType.THE_END, 1)
		assertEquals(IslandType.HUB, plan(IslandType.GARDEN).stops.last().island)
		assertEquals(3, plan(IslandType.GARDEN).stops.size)
	}

	@Test
	fun `closed islands are named with their reason`() {
		for (island in listOf(IslandType.SAFARI, IslandType.WINTER, IslandType.SPIDER_DEN)) status[island] = missing(island, 2)
		status[IslandType.THE_END] = IslandSouls(emptyList(), emptyList(), FairySouls.on(IslandType.THE_END), null)
		isWorkshopOpen = false
		lock("spider", "top", "arachne")
		val plan = plan()
		assertTrue(plan.stops.isEmpty(), "${plan.stops.map { it.island }}")
		val reasons = plan.skipped.associate { it.island to it.reason }
		assertEquals("needs a Safari ticket", reasons[IslandType.SAFARI])
		assertEquals("closed until Late Winter", reasons[IslandType.WINTER])
		assertEquals("its count is not known", reasons[IslandType.THE_END])
		assertTrue("no unlocked warp leads to" in reasons.getValue(IslandType.SPIDER_DEN), reasons[IslandType.SPIDER_DEN])
		isWorkshopOpen = true
		assertEquals(listOf(IslandType.WINTER), plan().stops.map { it.island })
	}

	@Test
	fun `nobody travels for a soul an NPC sells`() {
		val isle = IslandType.CRIMSON_ISLE
		val sold = FairySouls.on(isle).single { it.isSold }
		status[isle] = missing(isle, 1) { it.isSold }
		assertTrue(plan().stops.isEmpty())
		assertEquals("an NPC wants coins for what is left", plan().skipped.single().reason)
		// Nor when it is only one of those that may be missing.
		status[isle] = IslandSouls(FairySouls.on(isle) - sold, emptyList(), listOf(sold), 1)
		assertTrue(plan().stops.isEmpty())
		// Another one may be missing as well, and is the way in.
		val other = FairySouls.on(isle).first { !it.isSold }
		status[isle] = IslandSouls(FairySouls.on(isle) - sold - other, listOf(sold), listOf(other), 2)
		assertEquals(other, plan().stops.single().entry)
		assertTrue(plan().skipped.isEmpty())
	}

	@Test
	fun `an island is entered where the most souls are, by a warp that is open`() {
		status[IslandType.THE_PARK] = missing(IslandType.THE_PARK, 12)
		val entry = assertNotNull(plan().stops.single().entry)
		val parts = FairySouls.on(IslandType.THE_PARK).groupBy { Warps.pocket(it.island, it.place.x, it.place.y, it.place.z) }
		assertEquals(parts.values.maxOf { it.size }, parts.values.single { entry in it }.size)
		lock("jungle", "howl", "spirit", "soul")
		val open = assertNotNull(plan().stops.single().entry)
		assertNull(trip.blocker(IslandTrip.Target(open.island, open.place), world.now))
	}

	@Test
	fun `the way back leads to the next soul, or without a warp there to the island`() {
		val top = FairySouls.on(IslandType.DEEP_CAVERNS).first { Warps.pocket(it.island, it.place.x, it.place.y, it.place.z) != null }
		val deep = FairySouls.on(IslandType.DEEP_CAVERNS).first { Warps.pocket(it.island, it.place.x, it.place.y, it.place.z) == null }
		assertEquals(top.place.x, order.back(IslandType.DEEP_CAVERNS, top).place?.x)
		assertNull(order.back(IslandType.DEEP_CAVERNS, deep).place)
	}
}
