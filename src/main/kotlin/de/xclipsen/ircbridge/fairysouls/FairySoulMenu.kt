package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.IslandType
import de.xclipsen.ircbridge.automation.safety.BotChat

/** An item of an open menu: its name and lore, with or without colour codes. */
internal data class SoulMenuItem(val name: String, val lore: List<String>)

/** "[found]/[total]" as the game shows it. */
internal data class ShownCount(val found: Int, val total: Int)

/** Reads the game's Fairy Soul counts: the menu "Fairy Souls Guide" (`/quests`, "Find all Fairy Souls") and the tab list. Pure. */
internal object FairySoulMenu {
	fun isGuide(title: String): Boolean = BotChat.plain(title) == TITLE

	/** The counts per island in the guide's [items]. "Miscellaneous" and "The Rift" have no soul with a fixed place and are left out. */
	fun counts(items: List<SoulMenuItem>): Map<IslandType, ShownCount> {
		val counts = LinkedHashMap<IslandType, ShownCount>()
		for (item in items) {
			val island = ISLANDS[BotChat.plain(item.name).replace('’', '\'')] ?: continue
			counts[island] = item.lore.firstNotNullOfOrNull(::count) ?: continue
		}
		return counts
	}

	/** The counts of "Miscellaneous" and "The Rift", by those names: the souls without a fixed place. */
	fun others(items: List<SoulMenuItem>): Map<String, ShownCount> {
		val counts = LinkedHashMap<String, ShownCount>()
		for (item in items) {
			val name = BotChat.plain(item.name).takeIf { it in OTHERS } ?: continue
			counts[name] = item.lore.firstNotNullOfOrNull(::count) ?: continue
		}
		return counts
	}

	/** How many souls the open guide counts as found in all; null while one of its entries is missing. */
	fun total(counts: Map<IslandType, ShownCount>, others: Map<String, ShownCount>): Int? =
		if (counts.size < ISLANDS.size || others.size < OTHERS.size) null else counts.values.sumOf { it.found } + others.values.sumOf { it.found }

	/** The count of the tab list's line, or null without one. Whether it is the island's or that of all souls is not said there. */
	fun tabCount(lines: List<String>): ShownCount? = lines.firstNotNullOfOrNull(::count)

	private fun count(line: String): ShownCount? {
		val match = COUNT.matchEntire(BotChat.plain(line)) ?: return null
		val count = ShownCount(match.groupValues[1].toInt(), match.groupValues[2].toInt())
		return count.takeIf { it.total > 0 && it.found <= it.total }
	}

	private const val TITLE = "Fairy Souls Guide"
	const val MISCELLANEOUS = "Miscellaneous"
	const val RIFT = "The Rift"
	private val OTHERS = setOf(MISCELLANEOUS, RIFT)
	private val COUNT = Regex("Fairy Souls: (\\d{1,4})/(\\d{1,4})")

	/** The menu's names; where they differ from ours, the island was renamed or rebuilt. */
	private val ISLANDS = mapOf(
		"Hub" to IslandType.HUB,
		"Jerry's Workshop" to IslandType.WINTER,
		"The Farming Islands" to IslandType.THE_FARMING_ISLANDS,
		"Golemforge" to IslandType.GOLD_MINES,
		"Deep Caverns" to IslandType.DEEP_CAVERNS,
		"Dwarven Mines" to IslandType.DWARVEN_MINES,
		"Backwater Bayou" to IslandType.BACKWATER_BAYOU,
		"Lotus Atoll" to IslandType.LOTUS_ATOLL,
		"The Park" to IslandType.THE_PARK,
		"Moonglade Marsh" to IslandType.GALATEA,
		"Torrhus Canyon" to IslandType.TORRHUS_CANYON,
		"Spider's Den" to IslandType.SPIDER_DEN,
		"The End" to IslandType.THE_END,
		"Crimson Isle" to IslandType.CRIMSON_ISLE,
		"Dungeon Hub" to IslandType.DUNGEON_HUB,
		"Safari" to IslandType.SAFARI,
	)
}
