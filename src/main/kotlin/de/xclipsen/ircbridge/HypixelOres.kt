package de.xclipsen.ircbridge

import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.StainedGlassBlock
import net.minecraft.world.level.block.StainedGlassPaneBlock
import net.minecraft.world.level.block.state.BlockState

/**
 * SkyBlock ores by mining island, after SkyHanni's OreBlock table. The same Minecraft block can mean different things
 * per island: gray wool and cyan terracotta are Mithril in the Dwarven Mines but Hard Stone in the Crystal Hollows.
 * Hard Stone and plain stone are not ores. A family groups the blocks of one ore (all Mithril tiers, all Tungsten).
 */
object HypixelOres {
	const val GEMSTONE_PREFIX = "gemstone:"
	private val GRAY_WOOL: Block = Blocks.WOOL.pick(DyeColor.GRAY)
	private val LIGHT_BLUE_WOOL: Block = Blocks.WOOL.pick(DyeColor.LIGHT_BLUE)
	private val CYAN_TERRACOTTA: Block = Blocks.DYED_TERRACOTTA.pick(DyeColor.CYAN)
	private val BROWN_TERRACOTTA: Block = Blocks.DYED_TERRACOTTA.pick(DyeColor.BROWN)

	// The island and Glacite area only change with the tab list and scoreboard, so they are resolved once per area and
	// zone text.
	private class Context(val area: String?, val zone: String?, val islandSource: IslandType?, val island: IslandType?, val glacite: Boolean)

	/** Always changed as a whole: the look for a Pickobulus throw asks from the planner's thread. */
	@Volatile
	private var context = Context(null, null, null, null, false)
	private val contextIsland: IslandType? get() = context.island

	/** The ore family of [state] on the current island, or null when it is not a SkyBlock ore there. */
	fun family(state: BlockState): String? {
		val context = currentContext()
		return family(state.block, context.island ?: return null, context.glacite)
	}

	/** What [family] answers for besides the block: another number on another island or in the Glacite area. */
	fun place(): Int {
		val context = currentContext()
		return ((context.island?.ordinal ?: -1) + 1) * 2 + if (context.glacite) 1 else 0
	}

	private fun currentContext(): Context {
		val area = LocationTracker.currentArea
		val zone = LocationTracker.currentZone
		val source = LocationTracker.currentIsland
		var context = context
		if (area !== context.area || zone !== context.zone || source != context.islandSource) {
			val island = PickobulusHelperFeature.resolveMiningIsland()
			context = Context(area, zone, source, island, island == IslandType.MINESHAFT || isInGlaciteTunnels())
			this.context = context
		}
		return context
	}

	/**
	 * The ore family of [block] on [island], inside the Glacite area (Glacite Tunnels, Great Glacite Lake, Mineshafts)
	 * when [glacite]; null when it is not a SkyBlock ore there. Pure: for callers that know the island themselves.
	 */
	fun family(block: Block, island: IslandType, glacite: Boolean): String? {
		when (block) {
			GRAY_WOOL, CYAN_TERRACOTTA -> return if (island == IslandType.DWARVEN_MINES || glacite) MITHRIL else null
			Blocks.PRISMARINE, Blocks.PRISMARINE_BRICKS, Blocks.DARK_PRISMARINE, LIGHT_BLUE_WOOL ->
				return if (island == IslandType.DWARVEN_MINES || island == IslandType.CRYSTAL_HOLLOWS || glacite) MITHRIL else null
			Blocks.POLISHED_DIORITE -> return if (island == IslandType.DWARVEN_MINES || glacite) "titanium" else null
		}
		if (glacite) {
			when (block) {
				Blocks.TERRACOTTA, BROWN_TERRACOTTA, Blocks.SMOOTH_RED_SANDSTONE -> return "umber"
				Blocks.CLAY, Blocks.INFESTED_COBBLESTONE -> return "tungsten"
				Blocks.COBBLESTONE, Blocks.COBBLESTONE_SLAB, Blocks.COBBLESTONE_STAIRS -> if (island == IslandType.MINESHAFT) return "tungsten"
				Blocks.PACKED_ICE -> return "glacite"
			}
		}
		gemstoneColor(block)?.let { return GEMSTONE_PREFIX + it }
		VANILLA_ORES[block]?.let { return it }
		if (block == Blocks.OBSIDIAN && (island == IslandType.CRYSTAL_HOLLOWS || island == IslandType.MINESHAFT || island == IslandType.DEEP_CAVERNS)) return "obsidian"
		return null
	}

	/**
	 * Hard Stone, which is no ore ([family] is null): stone on a mining island, and in the Crystal Hollows also the gray
	 * wool and cyan terracotta that are Mithril in the Dwarven Mines.
	 */
	fun isHardStone(state: BlockState): Boolean {
		if (family(state) != null) return false
		val island = contextIsland ?: return false
		val block = state.block
		return block == Blocks.STONE || island == IslandType.CRYSTAL_HOLLOWS && (block == GRAY_WOOL || block == CYAN_TERRACOTTA)
	}

	/**
	 * Block strength of Hard Stone where it is known: 50 in the Crystal Hollows (instamined above 3000 Mining Speed). Not
	 * part of [strength], whose callers only learn from ores.
	 */
	fun hardStoneStrength(state: BlockState): Int? =
		if (isHardStone(state) && contextIsland == IslandType.CRYSTAL_HOLLOWS) HARD_STONE_STRENGTH else null

	fun isGemstone(family: String): Boolean = family.startsWith(GEMSTONE_PREFIX)

	/** Families Mining Spread applies to: every ore family except gemstones, which use Gemstone Spread. */
	fun isSpreadFamily(family: String): Boolean = family in SPREAD_FAMILIES

	/**
	 * Whether a mined block of [family] vanishes: Glacite and gemstones do, and in the Crystal Hollows everything; the
	 * other ores turn into bedrock until they grow back (recorded in the Dwarven Mines and Glacite Tunnels, December 2026).
	 */
	fun leavesAir(family: String): Boolean = leavesAir(family, contextIsland)

	/** Pure, like the [family] overload. */
	fun leavesAir(family: String, island: IslandType?): Boolean =
		family == "glacite" || isGemstone(family) || island == IslandType.CRYSTAL_HOLLOWS

	/** The ore family for Mining Spread predictions, or null for gemstones and non-ores. */
	fun spreadFamily(state: BlockState): String? = family(state)?.takeIf(::isSpreadFamily)

	/**
	 * Block strength of an ore on the current island (SkyHanni repo `block_strengths`), or null for non-ores. Hypixel's
	 * mining time follows from it and the player's Mining Speed, see [miningTicks].
	 */
	fun strength(state: BlockState): Int? = family(state)?.let { strength(state.block, it) }

	/** Block strength of [block] as an ore of [family] (see [family]); pure, like the [family] overload. */
	fun strength(block: Block, family: String): Int =
		when (block) {
			GRAY_WOOL, CYAN_TERRACOTTA -> 500
			Blocks.PRISMARINE, Blocks.PRISMARINE_BRICKS, Blocks.DARK_PRISMARINE -> 800
			LIGHT_BLUE_WOOL -> 1500
			Blocks.POLISHED_DIORITE -> 2000
			Blocks.PACKED_ICE -> 6000
			Blocks.OBSIDIAN -> 500
			else -> when {
				family == "umber" || family == "tungsten" -> 5600
				family.startsWith("pure_") -> 600
				isGemstone(family) -> GEMSTONE_STRENGTH[family.removePrefix(GEMSTONE_PREFIX)] ?: 3000
				else -> 30
			}
		}

	/**
	 * Ticks to break a block of [strength] at [miningSpeed], as SkyHanni computes it: one tick at 60× the strength
	 * (ores, metals and gemstones), four ticks from the soft cap of 20/3× the strength, otherwise strength × 30 / speed.
	 */
	fun miningTicks(strength: Int, miningSpeed: Double): Int = when {
		// Instant mining needs strictly more than 60× the strength; below that the rounding never goes under four ticks,
		// which is the soft cap (checked against the wiki's tick tables, exact halves round up).
		miningSpeed > strength * INSTANT_FACTOR -> 1
		else -> kotlin.math.floor(strength * 30.0 / miningSpeed + 0.5).toInt().coerceAtLeast(SOFT_CAP_TICKS)
	}

	/** Breaking Power a tool needs for [state] (wiki and NEU repo), or null for non-ores. */
	fun breakingPower(state: BlockState): Int? = family(state)?.let(::breakingPower)

	/** Breaking Power a tool needs for an ore of [family]; pure, like the [family] overload. */
	fun breakingPower(family: String): Int =
		when {
			family == MITHRIL || family == "obsidian" -> 4
			family == "titanium" -> 5
			family == "umber" || family == "tungsten" || family == "glacite" -> 9
			isGemstone(family) -> GEMSTONE_BREAKING_POWER[family.removePrefix(GEMSTONE_PREFIX)] ?: 7
			family == "coal" || family == "quartz" -> 1
			family == "iron" || family == "lapis" -> 2
			else -> 3
		}

	/** The "Breaking Power N" of a SkyBlock mining tool, or null when the item does not show one. */
	fun toolBreakingPower(stack: ItemStack): Int? = stack.get(DataComponents.LORE)?.lines()
		?.firstNotNullOfOrNull { BREAKING_POWER_LINE.find(it.string)?.groupValues?.get(1)?.toIntOrNull() }

	/**
	 * What one block of [state] is worth for the advisor: the Mithril Powder it drops (1 for gray, 2 for prismarine, 5 for
	 * light blue Mithril, per the wiki) or, for Umber and Tungsten, its drops (wiki: 1, brown terracotta 2, red sandstone
	 * and clay 3); every other ore counts as one block.
	 */
	fun value(state: BlockState): Double = when (state.block) {
		Blocks.PRISMARINE, Blocks.PRISMARINE_BRICKS, Blocks.DARK_PRISMARINE -> if (family(state) == MITHRIL) 2.0 else 1.0
		LIGHT_BLUE_WOOL -> if (family(state) == MITHRIL) 5.0 else 1.0
		BROWN_TERRACOTTA -> if (family(state) == "umber") 2.0 else 1.0
		Blocks.SMOOTH_RED_SANDSTONE, Blocks.CLAY -> if (family(state) in METALS) 3.0 else 1.0
		else -> 1.0
	}

	/** [value] of an average block of [family] as the player mines it: Umber and Tungsten mix blocks of 1 to 3 drops. */
	fun averageValue(family: String, mined: BlockState): Double = if (family in METALS) AVERAGE_METAL_DROPS else value(mined)

	/** SkyBlock mining tools (drills, pickaxes, gauntlets) list a "Breaking Power" stat in their lore. */
	fun isMiningTool(stack: ItemStack): Boolean =
		stack.get(DataComponents.LORE)?.lines()?.any { it.string.contains("Breaking Power") } == true

	// Hypixel names the Glacite Tunnels in the sidebar zone (tab list area "Dwarven Mines"); older lobbies showed them
	// as the tab list area, so both count.
	private fun isInGlaciteTunnels(): Boolean =
		isGlaciteName(LocationTracker.currentArea) || isGlaciteName(LocationTracker.currentZone)

	internal fun isGlaciteName(name: String): Boolean =
		GLACITE_NAMES.any { name.contains(it, ignoreCase = true) }

	private fun gemstoneColor(block: Block): String? = when (block) {
		is StainedGlassBlock -> block.color.serializedName
		is StainedGlassPaneBlock -> block.color.serializedName
		else -> null
	}

	private const val MITHRIL = "mithril"
	private val METALS = setOf("umber", "tungsten")
	/** Counted over the exposed blocks of the Glacite Tunnels (21 % red sandstone, 29 % clay). */
	private const val AVERAGE_METAL_DROPS = 1.6
	private const val INSTANT_FACTOR = 60
	private const val SOFT_CAP_TICKS = 4
	private const val HARD_STONE_STRENGTH = 50
	private val BREAKING_POWER_LINE = Regex("""Breaking Power\s+(\d+)""")
	private val GEMSTONE_BREAKING_POWER = mapOf(
		"red" to 6, "orange" to 7, "purple" to 7, "lime" to 7, "light_blue" to 7, "white" to 7, "yellow" to 8,
		"magenta" to 9, "blue" to 9, "brown" to 9, "black" to 9, "green" to 9,
	)
	/** Since SkyBlock's November 2026 update (wiki, SkyHanni repo). */
	private val GEMSTONE_STRENGTH = mapOf(
		"red" to 2500, "orange" to 3000, "purple" to 3000, "lime" to 3000, "light_blue" to 3000, "yellow" to 3500,
		"magenta" to 4000, "white" to 3000, "blue" to 4000, "brown" to 4000, "black" to 4000, "green" to 4000,
	)

	private val GLACITE_NAMES = listOf("Glacite Tunnels", "Great Glacite Lake", "Glacite Mineshaft")
	private val VANILLA_ORES: Map<Block, String> = mapOf(
		Blocks.COAL_ORE to "coal",
		Blocks.IRON_ORE to "iron",
		Blocks.GOLD_ORE to "gold",
		Blocks.LAPIS_ORE to "lapis",
		Blocks.REDSTONE_ORE to "redstone",
		Blocks.EMERALD_ORE to "emerald",
		Blocks.DIAMOND_ORE to "diamond",
		Blocks.NETHER_QUARTZ_ORE to "quartz",
		Blocks.COAL_BLOCK to "pure_coal",
		Blocks.IRON_BLOCK to "pure_iron",
		Blocks.GOLD_BLOCK to "pure_gold",
		Blocks.LAPIS_BLOCK to "pure_lapis",
		Blocks.REDSTONE_BLOCK to "pure_redstone",
		Blocks.EMERALD_BLOCK to "pure_emerald",
		Blocks.DIAMOND_BLOCK to "pure_diamond",
		Blocks.QUARTZ_BLOCK to "pure_quartz",
	)
	private val SPREAD_FAMILIES: Set<String> = setOf(MITHRIL, "titanium", "umber", "tungsten", "glacite", "obsidian") + VANILLA_ORES.values
}
