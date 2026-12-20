package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerScoring
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType

/**
 * What the Auto Miner mines: the vein it chooses when it starts ([veinOf]), or every ore of the Glacite Tunnels while it
 * hunts Mineshafts ([TUNNEL_FAMILIES]). Pure, so the choice and the island filter are unit-tested.
 */
object AutoMinerTargets {
	private val VANILLA_ORES = listOf("coal", "iron", "gold", "lapis", "redstone", "emerald", "diamond", "quartz")

	/** A Mithril vein includes its Titanium (mined Mithril turns into Titanium; la 2026-12-20). */
	val MITHRIL_VEIN: Set<String> = setOf("mithril", "titanium")

	/** Every ore family of the Glacite Tunnels: what Mineshaft hunting mines there (each block counts towards a portal). */
	val TUNNEL_FAMILIES: Set<String> = setOf("mithril", "titanium", "umber", "tungsten", "glacite") +
		AutoMinerScoring.GEMSTONE_COLORS.values.map { HypixelOres.GEMSTONE_PREFIX + it }

	/** Every ore family a vein can be of: the tunnel ores and gemstones, Obsidian, the vanilla ores and their pure forms. */
	val VEIN_FAMILIES: Set<String> = TUNNEL_FAMILIES + "obsidian" + VANILLA_ORES + VANILLA_ORES.map { "pure_$it" }

	/** The families of the vein [family] belongs to: Mithril and Titanium together, any other ore alone. */
	fun veinFamilies(family: String): Set<String> = if (family in MITHRIL_VEIN) MITHRIL_VEIN else setOf(family)

	/**
	 * The vein the Auto Miner works until it is restarted (la 2026-12-20): the ore under the crosshair ([crosshair]'s
	 * family), else the most common one among [counts] (blocks in reach per family, a Mithril vein counting its Titanium
	 * too; a tie goes to the alphabetically first). Null when neither names an ore.
	 */
	fun veinOf(crosshair: String?, counts: Map<String, Int>): Set<String>? {
		crosshair?.let { return veinFamilies(it) }
		val perVein = HashMap<Set<String>, Int>()
		for ((family, count) in counts) if (count > 0) perVein.merge(veinFamilies(family), count, Int::plus)
		return perVein.entries.maxWithOrNull(compareBy<Map.Entry<Set<String>, Int>> { it.value }.thenByDescending { it.key.min() })?.key
	}

	/** A label for [vein]: its families, Mithril first. */
	fun veinLabel(vein: Set<String>): String = vein.sortedBy { if (it == "mithril") "" else it }.joinToString("+")

	/**
	 * The families of [families] that exist where the player mines: gemstones only in the Crystal Hollows and the
	 * Glacite area ([glacite]), since the stained glass elsewhere (the Dwarven Mines) is decoration. Everything else is
	 * already island-aware in [HypixelOres.family].
	 */
	fun usable(families: Set<String>, island: IslandType?, glacite: Boolean): Set<String> {
		val gemstones = island == IslandType.CRYSTAL_HOLLOWS || glacite
		return if (gemstones) families else families.filterTo(HashSet()) { !HypixelOres.isGemstone(it) }
	}
}
