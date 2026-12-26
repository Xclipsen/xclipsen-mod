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
	fun `pads beside a landing are known, and nobody lands on one`() {
		for (warp in warps) {
			val at = warp.landing ?: continue
			for (pad in assertNotNull(warp.pads)) {
				assertTrue(pad.distance(at.x, at.z) in 0.5..10.0, "${warp.id} ${pad.distance(at.x, at.z)}")
				assertTrue(pad.minY <= at.y + 4 && pad.maxY >= at.y - 5, warp.id)
			}
		}
		assertEquals(setOf("wizard", "void", "barn", "rift"), warps.filter { it.landsBesidePad }.map { it.id }.toSet())
		assertTrue(warps.filter { it.id in listOf("park", "golem", "spider", "torrhus") }.all { !it.pads.isNullOrEmpty() })
		assertEquals(2, warps.single { it.id == "void" }.pads?.size)
	}

	@Test
	fun `without the pad list no warp is taken`() {
		val blind = Warps.parse(Warps.resource()) { null }.warps
		assertEquals(warps.map { it.id }, blind.map { it.id }, "the names stay, so nothing learned about them is lost")
		assertTrue(blind.none { it.usable })
		assertTrue(blind.all { it.landsBesidePad })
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
		assertEquals(listOf("Wizard Tower", null, "Wizard Tower"), listOf("wizard", "hub", "rift").map(::pocket))
		assertEquals(listOf("The Barn", null, null, null), listOf("barn", "desert", "trapper", "glowing").map(::pocket))
		assertEquals(listOf("Void Sepulture", null, null), listOf("void", "end", "drag").map(::pocket))
		val park = listOf("park", "jungle", "howl", "spirit", "soul").map(::pocket)
		assertEquals(5, park.filterNotNull().toSet().size, "$park")
		assertNull(Warps.pocket(IslandType.DWARVEN_MINES, 126.5, 197.0, 192.5), "the Royal Palace is over the tunnels, not in them")
		assertTrue(listed.pockets.map { it.island }.all { Warps.on(it).isNotEmpty() })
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
