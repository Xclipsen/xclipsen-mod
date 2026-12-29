package de.xclipsen.ircbridge.path

import de.xclipsen.ircbridge.IslandType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bundled NPCs, and what a typed name means ([NpcList]). */
class NpcListTest {
	private val hub = IslandType.HUB
	private val npcs = NpcList.parse(NpcList.resource())

	private fun meant(typed: String, here: IslandType = hub) = NpcList.meant(typed, here).map { it.fullName }

	@Test
	fun `the bundled list is complete and every line of it is good`() {
		assertEquals(606, npcs.size)
		assertEquals(682, npcs.sumOf { it.places.size })
		assertEquals(18, npcs.map { it.island }.distinct().size)
		assertEquals(npcs.size, NpcList.all.size)
		val left = setOf(IslandType.PRIVATE_ISLAND, IslandType.GARDEN, IslandType.MINESHAFT, IslandType.CATACOMBS, IslandType.KUUDRA_ARENA)
		assertTrue(npcs.none { it.island in left })
	}

	@Test
	fun `no two have the same full name, and it leads to exactly one from everywhere`() {
		assertEquals(npcs.size, npcs.map { NpcList.plain(it.fullName) }.distinct().size)
		for (npc in NpcList.all) for (here in setOf(npc.island, if (npc.island == IslandType.THE_RIFT) IslandType.THE_RIFT else hub)) {
			assertEquals(listOf(npc), NpcList.meant(npc.fullName, here), npc.fullName)
		}
	}

	@Test
	fun `every suggestion leads to the one it stands for`() {
		for (here in listOf(hub, IslandType.DWARVEN_MINES, IslandType.THE_RIFT, IslandType.BACKWATER_BAYOU)) for (typed in listOf("", "b", "ma", "forg", "baha", "lift")) {
			val suggestions = NpcList.suggestions(typed, here)
			assertTrue(suggestions.isNotEmpty() && suggestions.size <= 100, "$typed on $here")
			for (suggestion in suggestions) assertEquals(1, NpcList.meant(suggestion, here).size, "$suggestion on $here")
		}
	}

	@Test
	fun `case and punctuation do not count`() {
		assertEquals(listOf("Shen's Agent (Hub)"), meant("shens AGENT"))
		assertEquals(listOf("Dr. Stone (Dwarven Mines)"), meant("dr stone"))
		assertEquals(listOf("Romeo & Juliette (The Park)"), meant("  romeo juliette "))
		assertEquals("ticket master far reserve", NpcList.plain("Ticket Master (Far Reserve)"))
		assertTrue(meant("...").isEmpty())
		assertTrue(meant("").isEmpty())
	}

	@Test
	fun `exact before prefix before word start before the middle of a word`() {
		assertEquals(NameMatch.EXACT, NameMatch.of("jerry", "jerry"))
		assertEquals(NameMatch.PREFIX, NameMatch.of("jerrys cat", "jerry"))
		assertEquals(NameMatch.WORD, NameMatch.of("st jerry", "jerry"))
		assertEquals(NameMatch.PART, NameMatch.of("tom", "om"))
		assertNull(NameMatch.of("tom", "tim"))
		// "Banker" is a name of its own beside "Banker John" and others.
		assertEquals(listOf("Banker (Hub)"), meant("banker", IslandType.GOLD_MINES))
		assertEquals(listOf("Banker John"), NpcList.meant("banker j", hub).map { it.name })
		assertEquals(listOf("St. Jerry"), NpcList.meant("st jer", hub).map { it.name })
	}

	@Test
	fun `among equals the island the player is on decides, else all are named`() {
		assertEquals(listOf(IslandType.DEEP_CAVERNS), NpcList.meant("rhys", IslandType.DEEP_CAVERNS).map { it.island })
		assertEquals(setOf(IslandType.DEEP_CAVERNS, IslandType.DWARVEN_MINES), NpcList.meant("rhys", hub).map { it.island }.toSet())
		assertEquals(listOf(IslandType.DWARVEN_MINES), NpcList.meant("rhys dwarven", hub).map { it.island })
		// A better match elsewhere beats a worse one here.
		assertEquals(listOf("Tia The Fairy"), NpcList.meant("tia the fairy", IslandType.DWARVEN_MINES).map { it.name })
		assertTrue(NpcList.meant("ticket master", IslandType.DWARVEN_MINES).size > 5)
	}

	@Test
	fun `the island alone is no name`() {
		assertEquals(listOf("Hub Selector"), NpcList.meant("hub", IslandType.DUNGEON_HUB).map { it.name })
		assertTrue(NpcList.meant("golemforge", hub).isEmpty())
	}

	@Test
	fun `the Rift only for those who are in it`() {
		assertTrue(meant("roosterzilla").isEmpty())
		assertEquals("Roosterzilla", NpcList.inRift("roosterzilla")?.name)
		assertEquals(listOf("Roosterzilla"), NpcList.meant("roosterzilla", IslandType.THE_RIFT).map { it.name })
		assertEquals(listOf(hub), NpcList.meant("shania", hub).map { it.island })
		assertEquals(listOf(IslandType.THE_RIFT), NpcList.meant("shania", IslandType.THE_RIFT).map { it.island })
		assertEquals(listOf("Shania"), NpcList.suggestions("shania", hub))
		assertNull(NpcList.inRift("nobody of that name"))
	}

	@Test
	fun `other names find them and tell them by their name tag`() {
		assertEquals(listOf("Bank (Mage)"), NpcList.meant("Belanor", hub).map { it.name })
		assertEquals(listOf("Brigette"), NpcList.meant("britette", hub).map { it.name })
		assertEquals(listOf("Dax"), NpcList.meant("Murkwater Loch", hub).map { it.name })
		val bank = NpcList.meant("bank mage", hub).single()
		assertTrue(bank.isNamed("Belanor"))
		val lift = NpcList.meant("lift operator slimehill", hub).single()
		assertTrue(lift.isNamed("Lift Operator") && lift.hasTwins)
		assertFalse(lift.isNamed("Rhys"))
		assertEquals(5, NpcList.meant("forger", IslandType.DWARVEN_MINES).single().places.size)
	}

	@Test
	fun `a bad line is refused`() {
		fun list(vararg lines: String) = """{"format": 1, "npcs": [${lines.joinToString()}]}"""
		val good = """{"name": "Sam", "island": "HUB", "at": [[1, 70, 2]]}"""
		assertEquals(1, NpcList.parse(list(good)).size)
		assertFailsWith<IllegalArgumentException> { NpcList.parse(list(good, good.replace("Sam", "SAM"))) }
		assertFailsWith<IllegalArgumentException> { NpcList.parse(list(good.replace("HUB", "NONE"))) }
		assertFailsWith<IllegalArgumentException> { NpcList.parse(list(good.replace("[[1, 70, 2]]", "[]"))) }
		assertFailsWith<IllegalArgumentException> { NpcList.parse(list(good.replace("70", "900"))) }
		assertFailsWith<IllegalArgumentException> { NpcList.parse(list(good.replace("Sam", "§aSam"))) }
		assertFailsWith<IllegalArgumentException> { NpcList.parse(list(good).replace("\"format\": 1", "\"format\": 2")) }
	}
}
