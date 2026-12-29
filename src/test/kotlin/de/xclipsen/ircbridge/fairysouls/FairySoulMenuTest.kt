package de.xclipsen.ircbridge.fairysouls

import com.google.gson.JsonParser
import de.xclipsen.ircbridge.IslandType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The menus as Hypixel sent them on 2026-12-28, down to the items that matter (`fairysouls/menus.json`). */
class FairySoulMenuTest {
	private class Menu(val title: String, val items: List<SoulMenuItem>)

	private val menus = JsonParser.parseString(checkNotNull(javaClass.getResource("/fairysouls/menus.json")).readText()).asJsonArray.map { menu ->
		Menu(
			menu.asJsonObject["title"].asString,
			menu.asJsonObject["items"].asJsonArray.map { item ->
				SoulMenuItem(item.asJsonObject["name"].asString, item.asJsonObject["lore"].asJsonArray.map { it.asString })
			},
		)
	}
	private val guide = menus.single { FairySoulMenu.isGuide(it.title) }

	@Test
	fun `the guide has a count for every island of the list`() {
		val counts = FairySoulMenu.counts(guide.items)
		assertEquals(FairySouls.islands, counts.keys)
		for ((island, count) in counts) assertEquals(FairySouls.on(island).size, count.total, island.name)
		assertEquals(ShownCount(80, 81), counts[IslandType.HUB])
		assertEquals(ShownCount(1, 13), counts[IslandType.GALATEA])
		assertEquals(ShownCount(1, 15), counts[IslandType.GOLD_MINES])
		assertEquals(ShownCount(0, 5), counts[IslandType.WINTER])
		// The menu's own sums are 106/295, with 4/17 of "Miscellaneous" and 0/1 of the Rift.
		assertEquals(106 - 4, counts.values.sumOf { it.found })
		assertEquals(295 - 18, counts.values.sumOf { it.total })
	}

	@Test
	fun `the souls without a fixed place, and the sum over all entries`() {
		val others = FairySoulMenu.others(guide.items)
		assertEquals(mapOf(FairySoulMenu.MISCELLANEOUS to ShownCount(4, 17), FairySoulMenu.RIFT to ShownCount(0, 1)), others)
		assertEquals(106, FairySoulMenu.total(FairySoulMenu.counts(guide.items), others))
		assertNull(FairySoulMenu.total(FairySoulMenu.counts(guide.items), others - FairySoulMenu.RIFT))
		assertNull(FairySoulMenu.total(FairySoulMenu.counts(guide.items.drop(3)), others))
		for (hints in listOf(UnplacedSouls.hints(others), UnplacedSouls.hints(emptyMap()))) assertEquals(7, hints.size)
		assertTrue("Miscellaneous 4/17 and The Rift 0/1" in UnplacedSouls.hints(others).first())
		assertEquals(6, UnplacedSouls.hints(others + (FairySoulMenu.RIFT to ShownCount(1, 1))).size)
		assertTrue(UnplacedSouls.hints(others.mapValues { ShownCount(it.value.total, it.value.total) }).isEmpty())
	}

	@Test
	fun `the other menus have no counts`() {
		assertEquals(4, menus.size)
		for (menu in menus - guide) assertTrue(FairySoulMenu.counts(menu.items).isEmpty(), menu.title)
	}

	@Test
	fun `names count and not slots, and what has not arrived is left out`() {
		val counts = FairySoulMenu.counts(guide.items.reversed().filter { "Hub" !in it.name } + SoulMenuItem("§dHub", emptyList()))
		assertEquals(FairySouls.islands - IslandType.HUB - IslandType.DUNGEON_HUB, counts.keys)
	}

	@Test
	fun `plain text and other signs are fine`() {
		val counts = FairySoulMenu.counts(listOf(SoulMenuItem("Spider’s Den", listOf("Fairy Souls: 3/19")), SoulMenuItem("Hub", listOf("Fairy Souls: 90/81"))))
		assertEquals(mapOf(IslandType.SPIDER_DEN to ShownCount(3, 19)), counts)
	}

	@Test
	fun `the tab list's line`() {
		assertEquals(ShownCount(80, 81), FairySoulMenu.tabCount(listOf("Area: Hub", " Fairy Souls: §d80§7/§d81", "Profile: Pear")))
		assertNull(FairySoulMenu.tabCount(listOf("Area: Hub", "Fairy Souls: unknown", "Someone Fairy Souls: 1/2")))
	}
}
