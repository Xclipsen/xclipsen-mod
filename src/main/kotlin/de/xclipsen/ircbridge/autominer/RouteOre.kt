package de.xclipsen.ircbridge.autominer

/** The ores of the Glacite Tunnels the Route Miner can be told to mine, in the order of its settings; [color] marks their waypoints. */
internal enum class RouteOre(val label: String, val family: String, val color: String) {
	UMBER("Umber", "umber", "#C2703D"),
	TUNGSTEN("Tungsten", "tungsten", "#9AA3AD"),
	GLACITE("Glacite", "glacite", "#A8E4FF"),
	AMBER("Amber", "gemstone:orange", "#FFAA00"),
	AMETHYST("Amethyst", "gemstone:purple", "#AA00AA"),
	AQUAMARINE("Aquamarine", "gemstone:blue", "#5555FF"),
	CITRINE("Citrine", "gemstone:brown", "#A0522D"),
	JADE("Jade", "gemstone:lime", "#55FF55"),
	ONYX("Onyx", "gemstone:black", "#555555"),
	PERIDOT("Peridot", "gemstone:green", "#00AA00"),
	RUBY("Ruby", "gemstone:red", "#FF5555"),
	SAPPHIRE("Sapphire", "gemstone:light_blue", "#55FFFF"),
	TOPAZ("Topaz", "gemstone:yellow", "#FFFF55"),
	;

	/** As the config stores it. */
	val id = label.lowercase()
	val isGemstone get() = family.startsWith("gemstone:")

	companion object {
		val DEFAULT = listOf(UMBER, TUNGSTEN)

		/** The known ores among [ids], in the settings' order. */
		fun of(ids: Collection<String>): List<RouteOre> = entries.filter { it.id in ids }

		/** The ore a waypoint [name] speaks of ("Umber", "ruby corner"), or null. */
		fun named(name: String): RouteOre? = entries.firstOrNull { name.contains(it.label, ignoreCase = true) }
	}
}
