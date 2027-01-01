package de.xclipsen.ircbridge

/**
 * The module categories in the order of their filter chips. Every module belongs to exactly one.
 */
enum class ConfigCategory(val label: String) {
	MINING("Mining"),
	GARDEN("Garden"),
	GALATEA("Galatea"),
	SAFARI("Safari"),
	DUNGEON("Dungeon"),
	SKYBLOCK("SkyBlock"),
	VISUALS("Visuals"),
	CONTROLS("Controls"),
	SOCIAL("Social"),
	SYSTEM("System"),
	;

	companion object {
		/** The category named [id] (enum name, any case), or null for blank and unknown ids. */
		fun fromId(id: String?): ConfigCategory? {
			val candidate = id?.trim().orEmpty()
			if (candidate.isEmpty()) return null
			return entries.firstOrNull { it.name.equals(candidate, ignoreCase = true) }
		}
	}
}

/**
 * What the module list shows: everything, what is switched on, what belongs to the current island, or one category. The
 * persisted `uiLastCategory` holds [id].
 */
internal class ModuleFilter private constructor(val id: String, val label: String, val category: ConfigCategory?) {
	companion object {
		val ALL = ModuleFilter("ALL", "All", null)
		val ON = ModuleFilter("ON", "On", null)
		val HERE = ModuleFilter("HERE", "Here", null)
		private val CATEGORIES = ConfigCategory.entries.map { ModuleFilter(it.name, it.label, it) }
		val entries: List<ModuleFilter> = listOf(ALL, ON, HERE) + CATEGORIES

		fun of(category: ConfigCategory): ModuleFilter = CATEGORIES[category.ordinal]

		fun fromId(id: String?): ModuleFilter? = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }

		fun normalizedId(id: String?): String = fromId(id)?.id.orEmpty()

		/** The category with the modules for [island], or null where no category belongs to the island. */
		fun categoryFor(island: IslandType?): ConfigCategory? = when (island) {
			IslandType.GOLD_MINES, IslandType.DEEP_CAVERNS, IslandType.DWARVEN_MINES, IslandType.CRYSTAL_HOLLOWS, IslandType.MINESHAFT -> ConfigCategory.MINING
			IslandType.GARDEN, IslandType.GARDEN_GUEST -> ConfigCategory.GARDEN
			IslandType.GALATEA, IslandType.TORRHUS_CANYON -> ConfigCategory.GALATEA
			IslandType.SAFARI -> ConfigCategory.SAFARI
			IslandType.DUNGEON_HUB, IslandType.CATACOMBS -> ConfigCategory.DUNGEON
			else -> null
		}
	}
}
