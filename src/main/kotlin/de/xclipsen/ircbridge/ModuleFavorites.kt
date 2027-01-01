package de.xclipsen.ircbridge

/**
 * The modules the player keeps on top of the module list, in the order they put them in: [ConfigSection] names in
 * [BridgeConfig.menuFavorites].
 */
internal object ModuleFavorites {
	fun of(config: BridgeConfig): List<ConfigSection> = config.menuFavorites.mapNotNull(::section)

	fun normalize(names: List<String?>?): MutableList<String> = names.orEmpty().mapNotNull(::section).distinct().mapTo(mutableListOf()) { it.name }

	/** Adds [section] as the last favorite or takes it out; returns whether it is one now. */
	fun toggle(config: BridgeConfig, section: ConfigSection): Boolean {
		if (config.menuFavorites.remove(section.name)) return false
		config.menuFavorites += section.name
		return true
	}

	/** Puts [section] in front of the favorite [before], or behind all with null. */
	fun place(config: BridgeConfig, section: ConfigSection, before: ConfigSection?) {
		if (section == before) return
		val names = config.menuFavorites
		names.remove(section.name)
		val index = before?.let { names.indexOf(it.name) } ?: -1
		names.add(if (index < 0) names.size else index, section.name)
	}

	private fun section(name: String?): ConfigSection? = ConfigSection.entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) }
}
