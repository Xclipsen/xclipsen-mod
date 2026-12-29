package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The bundled list of Fairy Souls. */
class FairySoulsTest {
	private val souls = FairySouls.parse(FairySouls.resource())

	@Test
	fun `every island has as many souls as the game's menu counts there`() {
		val menu = mapOf(
			IslandType.HUB to 81, IslandType.CRIMSON_ISLE to 29, IslandType.DEEP_CAVERNS to 22, IslandType.THE_FARMING_ISLANDS to 20,
			IslandType.SPIDER_DEN to 19, IslandType.GOLD_MINES to 15, IslandType.DWARVEN_MINES to 15, IslandType.GALATEA to 13,
			IslandType.THE_END to 12, IslandType.THE_PARK to 12, IslandType.TORRHUS_CANYON to 12, IslandType.DUNGEON_HUB to 7,
			IslandType.LOTUS_ATOLL to 6, IslandType.BACKWATER_BAYOU to 5, IslandType.WINTER to 5, IslandType.SAFARI to 4,
		)
		assertEquals(menu, souls.groupingBy { it.island }.eachCount())
		assertEquals(277, souls.size)
		assertEquals(menu.keys, FairySouls.islands)
		assertEquals(81, FairySouls.on(IslandType.HUB).size)
		assertTrue(FairySouls.on(IslandType.GARDEN).isEmpty())
	}

	@Test
	fun `ids and places are there once`() {
		assertEquals(souls.size, souls.map { it.id }.toSet().size)
		assertEquals(souls.size, souls.map { it.island to it.at }.toSet().size)
	}

	@Test
	fun `known souls stand where the game has them`() {
		val spiritCave = assertNotNull(souls.find { it.id == "the_park_-475_100_-65" }, "NotEnoughUpdates still has its old place")
		assertEquals(BlockPos(-475, 100, -65), spiritCave.at)
		assertTrue("boom" in spiritCave.needs)
		assertEquals(listOf("hub_92_84_36"), souls.filter { it.since != null }.map { it.id })
	}

	@Test
	fun `a bad list is refused`() {
		fun list(vararg lines: String, retired: String = "[]") = """{"format": 1, "retired": $retired, "souls": [${lines.joinToString()}]}"""
		fun line(id: String = "hub_1_2_3", island: String = "HUB", at: String = "[1, 2, 3]", near: String = "[1, 3, 3]", needs: String = "[]") =
			"""{"id": "$id", "island": "$island", "at": $at, "near": $near, "needs": $needs}"""
		assertEquals(1, FairySouls.parse(list(line(needs = "[\"fire\"]"))).size)
		assertFailsWith<IllegalArgumentException> { FairySouls.parse(list(line(), line())) }
		assertFailsWith<IllegalArgumentException> { FairySouls.parse(list(line(), retired = "[\"hub_1_2_3\"]")) }
		assertFailsWith<IllegalArgumentException> { FairySouls.parse(list(line(id = "hub 1"))) }
		assertFailsWith<IllegalArgumentException> { FairySouls.parse(list(line(island = "MOON"))) }
		assertFailsWith<IllegalArgumentException> { FairySouls.parse(list(line(island = "UNKNOWN"))) }
		assertFailsWith<IllegalArgumentException> { FairySouls.parse(list(line(at = "[1, 900, 3]"))) }
		assertFailsWith<IllegalArgumentException> { FairySouls.parse(list(line(near = "[1, 2, 30]"))) }
		assertFailsWith<IllegalArgumentException> { FairySouls.parse(list(line(needs = "[\"luck\"]"))) }
	}
}
