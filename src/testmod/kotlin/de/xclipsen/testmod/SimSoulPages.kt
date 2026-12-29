package de.xclipsen.testmod

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.fairysouls.ShownCount

/**
 * An area of the "Fairy Souls Guide", as la's scan of 2026-12-28 has it: its [slot], its name in the menu and how many souls it
 * counts. [island] is null for the two whose souls have no fixed place.
 */
internal enum class SoulArea(val slot: Int, val label: String, val total: Int, val island: IslandType?, val more: List<String> = emptyList()) {
	MISCELLANEOUS(
		10, "Miscellaneous", 17, null,
		listOf(" §7Dungeons: §d8", " §7Fishing: §d5", " §7Garden: §d2", " §7Placeable: §d1", " §7Glacite Mineshafts: §d1"),
	),
	SAFARI(11, "Safari", 4, IslandType.SAFARI),
	THE_END(12, "The End", 12, IslandType.THE_END),
	FARMING_ISLANDS(13, "The Farming Islands", 20, IslandType.THE_FARMING_ISLANDS),
	DUNGEON_HUB(14, "Dungeon Hub", 7, IslandType.DUNGEON_HUB),
	JERRYS_WORKSHOP(15, "Jerry's Workshop", 5, IslandType.WINTER),
	GOLEMFORGE(16, "Golemforge", 15, IslandType.GOLD_MINES),
	THE_RIFT(19, "The Rift", 1, null),
	MOONGLADE_MARSH(20, "Moonglade Marsh", 13, IslandType.GALATEA),
	SPIDERS_DEN(21, "Spider's Den", 19, IslandType.SPIDER_DEN),
	THE_PARK(22, "The Park", 12, IslandType.THE_PARK),
	HUB(23, "Hub", 81, IslandType.HUB),
	LOTUS_ATOLL(24, "Lotus Atoll", 6, IslandType.LOTUS_ATOLL),
	CRIMSON_ISLE(25, "Crimson Isle", 29, IslandType.CRIMSON_ISLE),
	BACKWATER_BAYOU(28, "Backwater Bayou", 5, IslandType.BACKWATER_BAYOU),
	TORRHUS_CANYON(29, "Torrhus Canyon", 12, IslandType.TORRHUS_CANYON),
	DWARVEN_MINES(30, "Dwarven Mines", 15, IslandType.DWARVEN_MINES),
	DEEP_CAVERNS(31, "Deep Caverns", 22, IslandType.DEEP_CAVERNS),
	;

	companion object {
		fun of(island: IslandType): SoulArea? = entries.firstOrNull { it.island == island }
	}
}

/** The menus between the SkyBlock Menu and the Fairy Souls Guide, by their titles. */
internal enum class SoulPage(val title: String) {
	SKYBLOCK_MENU("SkyBlock Menu"),
	CHAPTERS("Quests & Chapters"),
	QUEST_LOG("Quest Log"),
	GUIDE("Fairy Souls Guide"),
}

/** One item of a [SoulPage], with Hypixel's own texts. A click leads to the menu [opens], [closes] it, or does nothing. */
internal class SoulPageItem(
	val slot: Int, val icon: Icon, val name: String, val lore: List<String> = emptyList(), val opens: SoulPage? = null, val closes: Boolean = false,
) {
	enum class Icon { SOUL, HEAD, PAPER, BOOK, QUILL, CLOCK, PLATE, ARROW, BARRIER }
}

/**
 * What the server's menus show, slot by slot (scans of 2026-12-28). Only what leads to the guide, and some of its neighbours, among
 * them one with nearly the same last line; the slots between are black glass. Pure.
 */
internal object SoulPages {
	/** Six rows. */
	const val SIZE = 54

	/** The page's items; [counts] has every area. */
	fun items(page: SoulPage, counts: Map<SoulArea, ShownCount>): List<SoulPageItem> = when (page) {
		SoulPage.SKYBLOCK_MENU -> listOf(
			SoulPageItem(21, SoulPageItem.Icon.BOOK, "§aRecipe Book", listOf("§eClick to view!")),
			SoulPageItem(
				23, SoulPageItem.Icon.QUILL, "§aQuests & Chapters",
				listOf(
					"§7Each island has its own series of", "§bChapters §7for you to complete!", "", "§7Complete tasks within a Chapter to",
					"§7earn small §6rewards§7, or complete", "§7entire Chapters to earn big ones!", "", "§7Some islands also have §aQuests §7for",
					"§7you to complete! Some items can only", "§7be obtained through Quests.", "", "§eClick to view!",
				),
				opens = SoulPage.CHAPTERS,
			),
			SoulPageItem(24, SoulPageItem.Icon.CLOCK, "§aCalendar and Events", listOf("§eClick to view!")),
			CLOSE,
		)
		SoulPage.CHAPTERS -> listOf(
			SoulPageItem(4, SoulPageItem.Icon.QUILL, "§aQuests & Chapters"),
			SoulPageItem(20, SoulPageItem.Icon.BOOK, "§bChapters", listOf("§8/chapters", "", "§7View your progression through the", "§bChapters §7of each island!", "", "§eClick to view!")),
			SoulPageItem(
				24, SoulPageItem.Icon.QUILL, "§aQuest Log", listOf("§8/quests", "", "§7View your active quests, progress,", "§7and rewards.", "", "§eClick to view!"),
				opens = SoulPage.QUEST_LOG,
			),
			back("SkyBlock Menu", SoulPage.SKYBLOCK_MENU),
			CLOSE,
		)
		SoulPage.QUEST_LOG -> listOf(
			SoulPageItem(4, SoulPageItem.Icon.QUILL, "§aQuest Log", listOf("§8/quests", "", "§7View your active quests, progress,", "§7and rewards.")),
			SoulPageItem(
				10, SoulPageItem.Icon.SOUL, "§eFind all Fairy Souls",
				listOf("", " §c✖ §eFound: §d${counts.values.sumOf { it.found }}§7/§d${counts.values.sumOf { it.total }}", "", "§7Forever ongoing quest...", "", "§eClick to view details!"),
				opens = SoulPage.GUIDE,
			),
			SoulPageItem(11, SoulPageItem.Icon.PAPER, "§eSelect a Faction", listOf("", " §c✖ §eTalk to Elle.")),
			SoulPageItem(21, SoulPageItem.Icon.PLATE, "§eDungeon Hub Racing", listOf("", " §c✖ §7Races Completed: §80§7/§a96", "", "§eClick to view progress!")),
			back("Quests & Chapters", SoulPage.CHAPTERS),
			CLOSE,
		)
		SoulPage.GUIDE -> SoulArea.entries.map { area ->
			val count = counts.getValue(area)
			SoulPageItem(area.slot, SoulPageItem.Icon.HEAD, "§d${area.label}", listOf("§7Fairy Souls: §e${count.found}§7/§d${count.total}") + area.more)
		} + back("Quest Log", SoulPage.QUEST_LOG) + CLOSE
	}

	private fun back(to: String, page: SoulPage) = SoulPageItem(48, SoulPageItem.Icon.ARROW, "§aGo Back", listOf("§7To $to"), opens = page)

	private val CLOSE = SoulPageItem(49, SoulPageItem.Icon.BARRIER, "§cClose", closes = true)
}
