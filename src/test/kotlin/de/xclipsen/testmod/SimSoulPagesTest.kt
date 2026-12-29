package de.xclipsen.testmod

import com.google.gson.JsonParser
import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.FakeMenuWorld
import de.xclipsen.ircbridge.automation.MenuItem
import de.xclipsen.ircbridge.automation.MenuStep
import de.xclipsen.ircbridge.automation.MenuWalk
import de.xclipsen.ircbridge.automation.run
import de.xclipsen.ircbridge.automation.safety.BotChat
import de.xclipsen.ircbridge.fairysouls.FairySoulMenu
import de.xclipsen.ircbridge.fairysouls.FairySouls
import de.xclipsen.ircbridge.fairysouls.ShownCount
import de.xclipsen.ircbridge.fairysouls.SoulMenuItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The simulated menus against what Hypixel sent on 2026-12-28 (`fairysouls/menus.json`) and against the mod's own reader. */
class SimSoulPagesTest {
	/** The counts of the scans. */
	private val scanned: Map<SoulArea, Int> = mapOf(
		SoulArea.MISCELLANEOUS to 4, SoulArea.SAFARI to 4, SoulArea.DUNGEON_HUB to 1, SoulArea.GOLEMFORGE to 1, SoulArea.MOONGLADE_MARSH to 1,
		SoulArea.THE_PARK to 1, SoulArea.HUB to 80, SoulArea.TORRHUS_CANYON to 1, SoulArea.DWARVEN_MINES to 12, SoulArea.DEEP_CAVERNS to 1,
	).let { found -> SoulArea.entries.associateWith { found[it] ?: 0 } }

	@Test
	fun `every scanned item is there with its slot, name and lore`() {
		val menus = JsonParser.parseString(checkNotNull(javaClass.getResource("/fairysouls/menus.json")).readText()).asJsonArray.map { it.asJsonObject }
		assertEquals(SoulPage.entries.map { it.title }, menus.map { it["title"].asString })
		for ((page, menu) in SoulPage.entries.zip(menus)) {
			val items = SoulPages.items(page, scanned).associateBy { it.slot }
			for (item in menu["items"].asJsonArray.map { it.asJsonObject }) {
				val ours = checkNotNull(items[item["slot"].asInt]) { "$page has nothing in slot ${item["slot"]}" }
				assertEquals(item["name"].asString, ours.name, "$page ${ours.slot}")
				assertEquals(item["lore"].asJsonArray.map { it.asString }, ours.lore, "$page ${ours.slot}")
			}
		}
	}

	@Test
	fun `every slot is used once and lies in the chest`() {
		for (page in SoulPage.entries) {
			val slots = SoulPages.items(page, scanned).map { it.slot }
			assertEquals(slots.distinct(), slots, page.title)
			assertTrue(slots.all { it in 0 until SoulPages.SIZE }, page.title)
		}
	}

	@Test
	fun `clicks lead from the SkyBlock Menu to the guide and back`() {
		fun opens(page: SoulPage, name: String) = SoulPages.items(page, scanned).single { it.name == name && it.opens != null }.opens
		assertEquals(SoulPage.CHAPTERS, opens(SoulPage.SKYBLOCK_MENU, "§aQuests & Chapters"))
		assertEquals(SoulPage.QUEST_LOG, opens(SoulPage.CHAPTERS, "§aQuest Log"))
		assertEquals(SoulPage.GUIDE, opens(SoulPage.QUEST_LOG, "§eFind all Fairy Souls"))
		assertEquals(SoulPage.QUEST_LOG, opens(SoulPage.GUIDE, "§aGo Back"))
		assertTrue(SoulPages.items(SoulPage.GUIDE, scanned).single { it.closes }.slot == 49)
	}

	@Test
	fun `the mod reads the guide as it is meant`() {
		val counts = FairySoulMenu.counts(SoulPages.items(SoulPage.GUIDE, scanned).map { SoulMenuItem(it.name, it.lore) })
		assertEquals(SoulArea.entries.mapNotNull { it.island }.toSet(), counts.keys)
		for ((island, count) in counts) SoulArea.of(island)!!.let { assertEquals(ShownCount(scanned.getValue(it), it.total), count, it.label) }
		assertTrue(FairySoulMenu.isGuide(SoulPage.GUIDE.title))
		assertEquals(1, SoulPage.entries.count { FairySoulMenu.isGuide(it.title) })
	}

	/** The mod's own way through menus, over the pages as the client reads them. */
	@Test
	fun `a walk goes from the SkyBlock Menu to the guide and reads it`() {
		val world = FakeMenuWorld()
		fun show(page: SoulPage) = world.later {
			world.show(page.title, SoulPages.items(page, scanned).map { MenuItem(it.slot, BotChat.plain(it.name), it.lore.map(BotChat::plain)) }.sortedBy { it.index })
		}
		world.onCommand = { command -> if (command == "sbmenu") show(SoulPage.SKYBLOCK_MENU) }
		world.onClick = { item ->
			val page = SoulPage.entries.single { it.title == world.open?.title }
			SoulPages.items(page, scanned).single { it.slot == item.index }.opens?.let(::show)
		}
		val ends = ArrayList<MenuWalk.Failure?>()
		val names = mapOf(
			SoulPage.SKYBLOCK_MENU.title to "Quests & Chapters", SoulPage.CHAPTERS.title to "Quest Log", SoulPage.QUEST_LOG.title to "Find all Fairy Souls",
		)
		val walk = MenuWalk(
			"the SkyBlock Menu", "sbmenu", { title -> SoulPage.entries.any { it.title == title } },
			{ title, items, _ ->
				val name = names[title]
				if (name == null) MenuStep.Done
				else items.firstOrNull { it.name == name && it.lore.any { line -> line.startsWith("Click to view") } }?.let { MenuStep.Click(it, opens = true) } ?: MenuStep.Wait
			},
			world = world,
		) { ends += it }
		world.run(walk)
		assertEquals(listOf<MenuWalk.Failure?>(null), ends)
		assertEquals(listOf("SkyBlock Menu" to 23, "Quests & Chapters" to 24, "Quest Log" to 10), world.clicks)
		val read = FairySoulMenu.counts(walk.lastMenu?.items.orEmpty().map { SoulMenuItem(it.name, it.lore) })
		assertEquals(ShownCount(80, 81), read[IslandType.HUB])
		assertEquals(FairySouls.islands, read.keys)
	}

	@Test
	fun `every island of the mod's list has an area of the same size`() {
		for (island in FairySouls.islands) assertEquals(FairySouls.on(island).size, SoulArea.of(island)?.total, island.name)
		assertEquals(295, SoulArea.entries.sumOf { it.total })
	}
}
