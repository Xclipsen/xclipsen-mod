package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.IslandType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bundled list of `/warp` destinations. */
class WarpsTest {
	private val listed = Warps.parse(Warps.resource())
	private val warps = listed.warps

	@Test
	fun `every line of the list is sound`() {
		assertEquals(48, warps.size)
		val names = warps.flatMap { it.aliases + it.id }
		assertEquals(names.size, names.toSet().size, "a name is there twice")
		for (warp in warps) {
			assertNotNull(warp.island.modeIdentifier, "${warp.id} is on no real island")
			if (warp.usable) assertNotNull(warp.landing, "${warp.id} has no landing")
		}
	}

	@Test
	fun `a bad list is refused`() {
		fun list(vararg lines: String) = """{"format": 1, "warps": [${lines.joinToString()}]}"""
		fun line(id: String = "forge", island: String = "DWARVEN_MINES", at: String = "[0.5, 149, -67.5]", also: String = "[]", radius: Int = 5) =
			"""{"id": "$id", "also": $also, "island": "$island", "at": $at, "radius": $radius, "needs": "scroll", "usable": true}"""
		assertEquals(1, Warps.parse(list(line())).warps.size)
		assertFailsWith<IllegalArgumentException> { Warps.parse(list(line(), line())) }
		assertFailsWith<IllegalArgumentException> { Warps.parse(list(line(), line(id = "camp", also = "[\"forge\"]"))) }
		assertFailsWith<IllegalArgumentException> { Warps.parse(list(line(island = "MOON"))) }
		assertFailsWith<IllegalArgumentException> { Warps.parse(list(line(at = "null"))) }
		assertFailsWith<IllegalArgumentException> { Warps.parse(list(line(at = "[0.5, 1490, -67.5]"))) }
		assertFailsWith<IllegalArgumentException> { Warps.parse(list(line(radius = 0))) }
		assertFailsWith<IllegalArgumentException> { Warps.parse(list(line(id = "forge now"))) }
	}

	@Test
	fun `nobody lands on a pad`() {
		for (warp in warps) {
			val at = warp.landing ?: continue
			for (pad in assertNotNull(TravelPads.on(warp.island)).filter { it.minY <= at.y + 4 && it.maxY >= at.y - 5 }) {
				assertTrue(pad.distance(at.x, at.z) >= 0.5, "${warp.id} ${pad.distance(at.x, at.z)}")
			}
		}
	}

	@Test
	fun `without the pad list no warp is taken`() {
		val blind = Warps.parse(Warps.resource()) { null }.warps
		assertEquals(warps.map { it.id }, blind.map { it.id }, "the names stay, so nothing learned about them is lost")
		assertTrue(blind.none { it.usable })
	}

	@Test
	fun `the distance to a pad is to its edge`() {
		val pad = assertNotNull(TravelPads.on(IslandType.HUB)).single { it.to == IslandType.THE_RIFT }
		assertEquals(1.5, pad.distance(44.5, 93.5))
		assertEquals(2.0, pad.distance(48.0, 96.0))
		assertEquals(5.0, pad.distance(40.0, 102.0))
		assertEquals(0.0, pad.distance(45.9, 97.9))
	}

	@Test
	fun `a destination is known by each of its names`() {
		assertEquals("camp", Warps.byName("basecamp")?.id)
		assertEquals("camp", Warps.byName("CAMP")?.id)
		assertEquals("galatea", Warps.byName("moonglade")?.id)
		assertNull(Warps.byName("nowhere"))
	}

	@Test
	fun `landings in a part of the island no way leads out of are known`() {
		fun pocket(id: String): String? = assertNotNull(Warps.byName(id)?.let { warp -> warp.landing?.let { it to warp.island } }).let { (at, island) -> Warps.pocket(island, at.x, at.y, at.z)?.name }
		assertEquals(listOf("Glacite Tunnels", null, null), listOf("camp", "forge", "dwarves").map(::pocket))
		assertEquals(listOf(null, null, null), listOf("wizard", "hub", "rift").map(::pocket), "ladders lead up both Wizard Towers")
		assertEquals(listOf("The Barn", null, null, null), listOf("barn", "desert", "trapper", "glowing").map(::pocket))
		assertEquals(listOf("Void Sepulture", null, null), listOf("void", "end", "drag").map(::pocket))
		val park = listOf("park", "jungle", "howl", "spirit", "soul").map(::pocket)
		assertEquals(5, park.filterNotNull().toSet().size, "$park")
		assertNull(Warps.pocket(IslandType.DWARVEN_MINES, 126.5, 197.0, 192.5), "the Royal Palace is over the tunnels, not in them")
		assertTrue((listed.pockets.map { it.island } + listed.detours.map { it.island }).all { Warps.on(it).isNotEmpty() })
	}

	@Test
	fun `the upper floor beside the base camp is far from its landing`() {
		assertTrue(around("camp", -0.5, 149.0, 244.5) && around("camp", 67.5, 144.0, 285.5))
		assertFalse(around("camp", 4.5, 128.0, 191.5) || around("camp", 91.5, 122.0, 397.5))
	}

	@Test
	fun `up the Wizard Tower it is far from everywhere, from there only to the hills`() {
		assertTrue(around("hub", 44.5, 119.0, 93.5) && around("castle", 47.5, 119.0, 96.5))
		assertTrue(around("wizard", 110.5, 119.0, 110.5) && around("wizard", -10.5, 180.0, 60.5) && around("wizard", -249.5, 130.0, 44.5))
		assertFalse(around("wizard", 47.5, 119.0, 96.5) || around("wizard", 36.5, 71.0, 51.5) || around("wizard", 91.5, 75.0, 173.5))
	}

	/** Whether the way from where [from] lands to ([x], [y], [z]) is a long one around. */
	private fun around(from: String, x: Double, y: Double, z: Double): Boolean {
		val warp = assertNotNull(Warps.byName(from))
		val at = assertNotNull(warp.landing)
		return Warps.leadsAround(warp.island, at.x, at.y, at.z, x, y, z)
	}

	@Test
	fun `drawn, movable and event destinations are never taken`() {
		val memory = FakeWarpMemory().memory
		val offered = IslandType.entries.flatMap { memory.usable(it, FakeWarpWorld.START_MS) }.map { it.id }.toSet()
		for (id in listOf("crystals", "garden", "home", "carnival")) assertFalse(id in offered, id)
		assertTrue("forge" in offered)
	}

	@Test
	fun `the Crystal Hollows warp counts only once it was seen to keep the server`() {
		val fake = FakeWarpMemory()
		fun offered() = fake.memory.usable(IslandType.CRYSTAL_HOLLOWS, FakeWarpWorld.START_MS).map { it.id }
		assertEquals(emptyList(), offered())
		fake.learned["nucleus"] = LearnedWarp().apply { lobby = LearnedWarp.NEW_LOBBY }
		assertEquals(emptyList(), offered())
		fake.learned["nucleus"] = LearnedWarp().apply { lobby = LearnedWarp.SAME_LOBBY }
		assertEquals(listOf("nucleus"), offered())
	}
}
