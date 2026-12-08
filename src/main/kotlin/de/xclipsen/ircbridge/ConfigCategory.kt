package de.xclipsen.ircbridge

/** The two sidebar groups of the ClickGUI categories. */
enum class ConfigCategoryGroup(val label: String) {
	ISLANDS("Inseln"),
	GENERAL("Allgemein"),
}

/**
 * The ClickGUI categories in sidebar order. Every module belongs to exactly one; the persisted `uiLastCategory` holds
 * the enum name.
 */
enum class ConfigCategory(val label: String, val group: ConfigCategoryGroup, val icon: XclipsenIcon) {
	MINING("Mining", ConfigCategoryGroup.ISLANDS, XclipsenIcon.MINING),
	GARDEN("Garden", ConfigCategoryGroup.ISLANDS, XclipsenIcon.GARDEN),
	GALATEA("Galatea", ConfigCategoryGroup.ISLANDS, XclipsenIcon.GALATEA),
	SAFARI("Safari", ConfigCategoryGroup.ISLANDS, XclipsenIcon.SAFARI),
	DUNGEON("Dungeon", ConfigCategoryGroup.ISLANDS, XclipsenIcon.DUNGEON),
	SKYBLOCK("SkyBlock", ConfigCategoryGroup.GENERAL, XclipsenIcon.SKYBLOCK),
	VISUALS("Visuals", ConfigCategoryGroup.GENERAL, XclipsenIcon.VISUALS),
	CONTROLS("Steuerung", ConfigCategoryGroup.GENERAL, XclipsenIcon.CONTROLS),
	SOCIAL("Social", ConfigCategoryGroup.GENERAL, XclipsenIcon.SOCIAL),
	SYSTEM("System", ConfigCategoryGroup.GENERAL, XclipsenIcon.SYSTEM),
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
