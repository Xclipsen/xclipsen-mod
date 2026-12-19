package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.AutoMinerScoring
import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import java.util.Locale

/**
 * The Auto Miner's "Targets" choices: each one is a key stored in the config and the [HypixelOres] families it stands
 * for. Pure, so the settings normalisation and the island filter are unit-tested.
 */
object AutoMinerTargets {
	class Target(val key: String, val label: String, val families: Set<String>)

	private val VANILLA_ORES = listOf("coal", "iron", "gold", "lapis", "redstone", "emerald", "diamond", "quartz")

	/** Every choice, in the order the settings list them. */
	val ALL: List<Target> = listOf(
		Target("mithril", "Mithril", setOf("mithril")),
		Target("titanium", "Titanium", setOf("titanium")),
		Target("umber", "Umber", setOf("umber")),
		Target("tungsten", "Tungsten", setOf("tungsten")),
		Target("glacite", "Glacite", setOf("glacite")),
	) + AutoMinerScoring.GEMSTONE_COLORS.map { (name, color) ->
		Target(name, name.replaceFirstChar { it.titlecase(Locale.ROOT) }, setOf(HypixelOres.GEMSTONE_PREFIX + color))
	} + listOf(
		Target("obsidian", "Obsidian", setOf("obsidian")),
		Target("ores", "Ores", VANILLA_ORES.toSet()),
		Target("pure_ores", "Pure Ores", VANILLA_ORES.map { "pure_$it" }.toSet()),
	)

	private val BY_KEY: Map<String, Target> = ALL.associateBy { it.key }

	/** A fresh config mines the Dwarven Mines' metals. */
	val DEFAULT_KEYS: List<String> = listOf("mithril", "titanium")

	/** Every ore family of the Glacite Tunnels: what Mineshaft hunting mines there (each block counts towards a portal). */
	val TUNNEL_FAMILIES: Set<String> = setOf("mithril", "titanium", "umber", "tungsten", "glacite") +
		AutoMinerScoring.GEMSTONE_COLORS.values.map { HypixelOres.GEMSTONE_PREFIX + it }

	/** Known keys of [keys], once each, in the order of [ALL]; unknown ones are dropped. */
	fun normalize(keys: List<String>?): MutableList<String> {
		val wanted = keys.orEmpty().mapTo(HashSet()) { it.trim().lowercase(Locale.ROOT) }
		return ALL.filter { it.key in wanted }.mapTo(ArrayList()) { it.key }
	}

	/** The label of choice [key] (the key itself when unknown). */
	fun label(key: String): String = BY_KEY[key]?.label ?: key

	/** The families of the chosen [keys]. */
	fun families(keys: Collection<String>): Set<String> = keys.flatMapTo(HashSet()) { BY_KEY[it]?.families.orEmpty() }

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
