package de.xclipsen.testmod

import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.IslandType
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks

/**
 * What the fake Dwarven Mines server lets a player mine, and how long it takes. Pure (block and coordinates in, values
 * out), shared by the server ([MiningSimulation]) and the client's pingless prediction ([MiningPrediction]); the ore
 * families, strengths, Breaking Power and tick formula are the main mod's [HypixelOres].
 *
 * Zones of the cached Dwarven Mines (Bobby folder 679, see `scripts/bobby-island-report.py`): the Mithril rows end
 * around z 207, the Glacite Tunnels' packed ice starts at z 192 and their Hard Stone at z 224. So z ≥ [GLACITE_MIN_Z]
 * is the Glacite Tunnels and [BASE_CAMP_MIN_Z]..207 the Dwarven Base Camp in front of them.
 */
object MiningOreRules {
	const val MITHRIL = "mithril"
	const val TITANIUM = MiningStats.TITANIUM
	const val GLACITE_MIN_Z = 208
	const val BASE_CAMP_MIN_Z = 176
	const val AREA = "Dwarven Mines"
	const val ZONE_GLACITE = "Glacite Tunnels"
	const val ZONE_BASE_CAMP = "Dwarven Base Camp"

	private const val GLACITE = "glacite"
	private val UMBER_TUNGSTEN = setOf("umber", "tungsten")
	private val GLACITE_FAMILIES = UMBER_TUNGSTEN + GLACITE
	private val GRAY_WOOL: Block = Blocks.WOOL.pick(DyeColor.GRAY)
	private val LIGHT_BLUE_WOOL: Block = Blocks.WOOL.pick(DyeColor.LIGHT_BLUE)
	private val CYAN_TERRACOTTA: Block = Blocks.DYED_TERRACOTTA.pick(DyeColor.CYAN)

	fun isGlacite(z: Int): Boolean = z >= GLACITE_MIN_Z

	/** The sidebar zone ("⏣ ...") at block z; empty where the sim names none. */
	fun zoneAt(z: Int): String = when {
		z >= GLACITE_MIN_Z -> ZONE_GLACITE
		z >= BASE_CAMP_MIN_Z -> ZONE_BASE_CAMP
		else -> ""
	}

	/**
	 * The tab-list area at block z. Hypixel shows "Area: Dwarven Mines" in the whole island, the Glacite Tunnels only as
	 * the sidebar zone; [glaciteAreaInTab] puts "Glacite Tunnels" in the area too (see [SimSettings.GLACITE_AREA_IN_TAB]).
	 */
	fun areaAt(z: Int, glaciteAreaInTab: Boolean): String = if (glaciteAreaInTab && isGlacite(z)) ZONE_GLACITE else AREA

	/**
	 * The ore family the server breaks at block z, or null: Mithril and Titanium everywhere, Umber, Tungsten, Glacite and
	 * gemstones only in the Glacite Tunnels. Everything else (Hard Stone, decoration glass, vanilla ores) does not break.
	 */
	fun mineableFamily(block: Block, z: Int): String? {
		val glacite = isGlacite(z)
		val family = HypixelOres.family(block, IslandType.DWARVEN_MINES, glacite) ?: return null
		return when {
			family == MITHRIL || family == TITANIUM -> family
			glacite && (family in GLACITE_FAMILIES || HypixelOres.isGemstone(family)) -> family
			else -> null
		}
	}

	/** How long a family takes to grow back; the ticks are sim settings ([MiningSimulation.regenDelay]). */
	enum class Regrowth { MITHRIL, UMBER_TUNGSTEN, GLACITE_GEMS }

	/** The regrowth class of [family]: Titanium goes with the Mithril it grows among. */
	fun regrowth(family: String): Regrowth = when {
		vanishes(family) -> Regrowth.GLACITE_GEMS
		family in UMBER_TUNGSTEN -> Regrowth.UMBER_TUNGSTEN
		else -> Regrowth.MITHRIL
	}

	/**
	 * What a mined block of [family] leaves behind until it grows back. Counted in la's Hypixel trace of 2026-12-19: packed
	 * ice, stained glass and panes became air in 69 of 69 breaks; Mithril, Titanium, Umber and Tungsten became bedrock.
	 */
	fun leftover(family: String): Block = if (vanishes(family)) Blocks.AIR else Blocks.BEDROCK

	private fun vanishes(family: String): Boolean = family == GLACITE || HypixelOres.isGemstone(family)

	/**
	 * Whether the mined [ore] at block z may come back where [current] stands now: only over its own [leftover], never over
	 * a block somebody placed there meanwhile.
	 */
	fun isMinedOut(current: Block, ore: Block, z: Int): Boolean = mineableFamily(ore, z)?.let { current == leftover(it) } ?: false

	/** The Mithril tier of [block] for the powder value, or null when it is no Mithril block. */
	fun mithrilTier(block: Block): MiningStats.Tier? = when (block) {
		GRAY_WOOL, CYAN_TERRACOTTA -> MiningStats.Tier.GRAY
		Blocks.PRISMARINE, Blocks.PRISMARINE_BRICKS, Blocks.DARK_PRISMARINE -> MiningStats.Tier.PRISMARINE
		LIGHT_BLUE_WOOL -> MiningStats.Tier.LIGHT_BLUE
		else -> null
	}

	/**
	 * Server ticks to break [block] at block z with a tool of [toolBreakingPower] and [miningSpeed], or null when it does
	 * not break (no ore there, or the tool's Breaking Power is too low).
	 */
	fun miningTicks(block: Block, z: Int, toolBreakingPower: Int?, miningSpeed: Int): Int? {
		val family = mineableFamily(block, z) ?: return null
		if ((toolBreakingPower ?: return null) < HypixelOres.breakingPower(family)) return null
		return HypixelOres.miningTicks(HypixelOres.strength(block, family), miningSpeed.toDouble())
	}
}
