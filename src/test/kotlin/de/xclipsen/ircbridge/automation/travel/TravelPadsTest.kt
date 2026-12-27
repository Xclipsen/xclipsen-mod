package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pad list of the mod (`pads.json`). Whether somebody can stand on its landings: `scripts/travel-pads-check.py`. */
class TravelPadsTest {
	private val pads = TravelPads.parse(TravelPads.resource()).pads

	private fun on(island: IslandType) = assertNotNull(TravelPads.on(island))

	private fun line(text: String) = """{"format":1,"pads":[$text],"noAbilities":[]}"""

	@Test
	fun `the list holds every kind and no box twice`() {
		assertEquals(setOf(PadKind.EXIT, PadKind.PORTAL, PadKind.PAD_INSIDE, PadKind.LIFT), pads.map { it.kind }.toSet())
		assertEquals(pads.size, IslandType.entries.sumOf { on(it).size })
		assertEquals(25, on(IslandType.DWARVEN_MINES).count { it.kind == PadKind.LIFT })
		assertTrue(on(IslandType.CRYSTAL_HOLLOWS).isEmpty())
		assertEquals(pads.size, pads.map { it.toString() }.toSet().size)
	}

	@Test
	fun `every ride ends off the pads`() {
		for (pad in pads) {
			val lands = pad.lands ?: continue
			val on = on(pad.island).filter { other ->
				other.gap(BlockPos.getX(lands), BlockPos.getZ(lands)) == 0 && BlockPos.getY(lands) in other.minY - 1..other.maxY + 3
			}
			assertTrue(on.isEmpty(), "$pad lands on $on")
		}
	}

	@Test
	fun `bad lines are refused`() {
		val good = """{"island":"HUB","kind":"exit","box":[1,2,3,4,5,6],"to":"THE_PARK","sure":"graph"}"""
		assertEquals(IslandType.THE_PARK, TravelPads.parse(line(good)).pads.single().to)
		for (bad in listOf(
			"$good,$good",
			good.replace("[1,2,3,4,5,6]", "[4,2,3,1,5,6]"),
			good.replace("[1,2,3,4,5,6]", "[1,2,3,4,5]"),
			good.replace("[1,2,3,4,5,6]", "[1,2,3,4,5,6],\"blocks\":64"),
			good.replace("[1,2,3,4,5,6]", "[1,2,3,4,5,6],\"blocks\":0"),
			good.replace(""","to":"THE_PARK"""", ""),
			good.replace("exit", "portal"),
			good.replace("\"graph\"", "\"seen\""),
			good.replace("HUB", "NOWHERE"),
			good.replace("\"sure\"", "\"lands\":[1,2,3],\"sure\""),
		)) assertFailsWith<IllegalArgumentException>(bad) { TravelPads.parse(line(bad)) }
	}

	@Test
	fun `exits are closed with two blocks around them, only on their island`() {
		// Hub to the Farming Islands: slime 85..88, 71, -155..-152, the feet at y 72.
		val hub = TravelPads.guard(IslandType.HUB)
		for (x in 83..90) assertTrue(hub.closed(x, 72, -153), "x $x")
		assertFalse(hub.closed(82, 72, -153))
		assertFalse(hub.closed(91, 72, -153))
		assertFalse(hub.closed(86, 80, -153), "a warp over it")
		assertFalse(TravelPads.guard(IslandType.THE_PARK).closed(86, 72, -153))
		assertFalse(TravelPads.guard(IslandType.UNKNOWN).closed(86, 72, -153))
	}

	@Test
	fun `a list that does not load opens nothing`() {
		assertNull(TravelPads.load { throw IllegalStateException("gone") })
		assertNull(TravelPads.load { line("{}") })
		assertNotNull(TravelPads.load(TravelPads::resource))
		// Its guard, and the warps read with it: PadGuardTest and WarpsTest.
		assertTrue(PadGuard(null).closed(0, 0, 0))
	}

	@Test
	fun `lifts are rides only once the player has tried one`() {
		assertTrue(TravelPads.links(IslandType.DWARVEN_MINES).isEmpty())
		assertEquals(25, TravelPads.links(IslandType.DWARVEN_MINES, lifts = true).size)
		assertEquals(8, TravelPads.links(IslandType.THE_PARK).size)
		assertEquals(2, TravelPads.links(IslandType.THE_FARMING_ISLANDS).size)
		// No exit is ever one, and a pad whose end nobody knows neither.
		for (island in IslandType.entries) for (link in TravelPads.links(island, lifts = true)) assertTrue(link.pad.kind != PadKind.EXIT)
		assertEquals(on(IslandType.HUB).count { it.lands != null }, TravelPads.links(IslandType.HUB).size)
	}

	@Test
	fun `a ride never costs less than the straight way to its end`() {
		for (island in IslandType.entries) for (link in TravelPads.links(island, lifts = true)) {
			val from = BlockPos.asLong(link.pad.minX - 3, link.pad.maxY + 1, link.pad.minZ)
			for (ticksPerBlock in listOf(1.2, 3.5)) assertTrue(link.cost(from, ticksPerBlock) >= WalkSearch.straight(from, link.to) - 1.0E-9, "${link.pad}")
			assertTrue(link.ticks in 10..120, "${link.pad} takes ${link.ticks} ticks")
		}
	}

	@Test
	fun `places without abilities`() {
		assertNotNull(TravelPads.noAbilities(IslandType.THE_RIFT, { null }, { null }))
		assertNotNull(TravelPads.noAbilities(IslandType.MINESHAFT, { "" }, { null }))
		assertNotNull(TravelPads.noAbilities(IslandType.CRIMSON_ISLE, { " ⏣ Dojo" }, { null }))
		assertNull(TravelPads.noAbilities(IslandType.CRIMSON_ISLE, { " ⏣ Scarleton" }, { null }))
		assertNotNull(TravelPads.noAbilities(IslandType.CRYSTAL_HOLLOWS, { "⏣ Jungle Temple" }, { null }))
		assertNull(TravelPads.noAbilities(IslandType.CRYSTAL_HOLLOWS, { "⏣ Jungle" }, { null }))
		assertNotNull(TravelPads.noAbilities(IslandType.DUNGEON_HUB, { null }, { "CANCEL_RACE_ITEM" }))
		assertNull(TravelPads.noAbilities(IslandType.DUNGEON_HUB, { null }, { "SKYBLOCK_MENU" }))
		assertNull(TravelPads.noAbilities(IslandType.HUB, { "⏣ Village" }, { null }))
	}
}
