package de.xclipsen.ircbridge

import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ColorCollection
import net.minecraft.world.level.block.state.BlockState
import java.util.IdentityHashMap
import kotlin.math.roundToInt

/** Reads one block of the level; [ChScannerFeature] returns air for chunks that are not loaded or only cached. */
fun interface ChBlockReader {
	fun state(x: Int, y: Int, z: Int): BlockState
}

/** The CH Scanner's option groups; each one has its own toggle. */
enum class ChScanGroup {
	CRYSTALS,
	MOB_SPOTS,
	GROTTOS_AND_DRAGON,
	WORM_FISHING,
}

/** The Crystal Hollows quarters a structure can stand in, by block coordinates (the island spans about 202..823). */
enum class ChQuarter {
	ANY,
	NUCLEUS,
	JUNGLE,
	PRECURSOR,
	GOBLIN,
	MITHRIL,
	MAGMA,
	;

	fun contains(x: Int, y: Int, z: Int): Boolean = when (this) {
		ANY -> true
		NUCLEUS -> x in 449..576 && z in 449..576
		JUNGLE -> x <= 576 && z <= 576
		PRECURSOR -> x > 448 && z > 448
		GOBLIN -> x <= 576 && z > 448
		MITHRIL -> x > 448 && z <= 576
		MAGMA -> y < 80
	}
}

/**
 * A structure found by one vertical column of blocks (bottom first, null for any block), adapted from Shizo's
 * WorldScanner. [anchorIndex] names the rarest block of the column: only that block is looked for while scanning, the
 * rest of the column is checked around it. The marker sits at the column's bottom plus the offset.
 */
enum class ChStructure(
	val displayName: String,
	val group: ChScanGroup,
	val quarter: ChQuarter,
	val anchorIndex: Int,
	val offsetX: Int,
	val offsetY: Int,
	val offsetZ: Int,
	val color: Int,
	columnOf: () -> List<Block?>,
) {
	KING("King", ChScanGroup.CRYSTALS, ChQuarter.GOBLIN, 0, 1, -1, 2, GOLD, {
		listOf(red(Blocks.WOOL), Blocks.DARK_OAK_STAIRS, Blocks.DARK_OAK_STAIRS, Blocks.DARK_OAK_STAIRS)
	}),
	QUEEN("Queen", ChScanGroup.CRYSTALS, ChQuarter.ANY, 5, 0, 5, 0, GOLD, {
		listOf(Blocks.STONE, Blocks.ACACIA_WOOD, Blocks.ACACIA_WOOD, Blocks.ACACIA_WOOD, Blocks.ACACIA_WOOD, Blocks.CAULDRON)
	}),
	DIVAN("Mines of Divan", ChScanGroup.CRYSTALS, ChQuarter.MITHRIL, 0, 0, 5, 0, GOLD, {
		listOf(Blocks.QUARTZ_PILLAR, Blocks.QUARTZ_STAIRS, Blocks.STONE_BRICK_STAIRS, Blocks.CHISELED_STONE_BRICKS)
	}),
	CITY("City", ChScanGroup.CRYSTALS, ChQuarter.PRECURSOR, 5, 24, 0, -17, GOLD, {
		listOf(
			Blocks.STONE_BRICKS, Blocks.COBBLESTONE, Blocks.COBBLESTONE, Blocks.COBBLESTONE, Blocks.COBBLESTONE,
			Blocks.COBBLESTONE_STAIRS, Blocks.POLISHED_ANDESITE, Blocks.POLISHED_ANDESITE, Blocks.DARK_OAK_STAIRS,
		)
	}),
	TEMPLE("Temple", ChScanGroup.CRYSTALS, ChQuarter.ANY, 12, -45, 47, -18, GOLD, {
		listOf(
			Blocks.BEDROCK, Blocks.BEDROCK, Blocks.BEDROCK, Blocks.BEDROCK, Blocks.STONE, Blocks.CLAY, Blocks.CLAY, Blocks.CLAY,
			Blocks.OAK_LEAVES, Blocks.OAK_LEAVES, dyed(Blocks.DYED_TERRACOTTA, DyeColor.LIME), dyed(Blocks.DYED_TERRACOTTA, DyeColor.LIME),
			dyed(Blocks.DYED_TERRACOTTA, DyeColor.GREEN),
		)
	}),
	BAL("Bal", ChScanGroup.CRYSTALS, ChQuarter.MAGMA, 1, 0, 1, 0, GOLD, { listOf(Blocks.LAVA) + List(10) { Blocks.BARRIER } }),
	CORLEONE_DOCK("Corleone Dock", ChScanGroup.MOB_SPOTS, ChQuarter.MITHRIL, 26, 23, 11, 17, GREEN, {
		List(4) { Blocks.STONE_BRICKS } + List(20) { null } + listOf(Blocks.STONE_BRICKS, Blocks.STONE_BRICKS, Blocks.FIRE, Blocks.STONE_BRICKS)
	}),
	CORLEONE_HOLE("Corleone Hole", ChScanGroup.MOB_SPOTS, ChQuarter.MITHRIL, 3, -18, -1, 29, GREEN, {
		listOf(Blocks.SMOOTH_STONE_SLAB, Blocks.POLISHED_ANDESITE, Blocks.STONE_BRICKS, Blocks.POLISHED_GRANITE)
	}),
	KEY_GUARDIAN_SPIRAL("Key Guardian Spiral", ChScanGroup.MOB_SPOTS, ChQuarter.JUNGLE, 2, 0, 0, 0, PURPLE, {
		listOf(Blocks.JUNGLE_STAIRS, Blocks.JUNGLE_PLANKS, Blocks.GLOWSTONE)
	}),
	KEY_GUARDIAN_TOWER("Key Guardian Tower", ChScanGroup.MOB_SPOTS, ChQuarter.JUNGLE, 2, 0, 0, 0, PURPLE, {
		listOf(Blocks.STONE, Blocks.POLISHED_GRANITE, Blocks.JUNGLE_SLAB)
	}),
	XALX("Xalx", ChScanGroup.MOB_SPOTS, ChQuarter.GOBLIN, 1, -2, 1, -2, GREEN, {
		listOf(Blocks.STONE, Blocks.COAL_BLOCK, Blocks.FIRE, Blocks.NETHER_QUARTZ_ORE) + List(7) { Blocks.AIR }
	}),
	PETE("Pete", ChScanGroup.MOB_SPOTS, ChQuarter.GOBLIN, 2, 0, 0, 0, GOLD, {
		listOf(Blocks.NETHERRACK, Blocks.FIRE, Blocks.IRON_BARS) + List(7) { Blocks.AIR }
	}),
	ODAWA("Odawa", ChScanGroup.MOB_SPOTS, ChQuarter.JUNGLE, 1, 0, 0, 0, GREEN, {
		listOf(Blocks.JUNGLE_LOG, Blocks.SPRUCE_STAIRS, Blocks.SPRUCE_STAIRS, Blocks.JUNGLE_LOG)
	}),
	GOLDEN_DRAGON("Golden Dragon", ChScanGroup.GROTTOS_AND_DRAGON, ChQuarter.ANY, 4, 0, -3, 5, WHITE, {
		listOf(Blocks.STONE, red(Blocks.DYED_TERRACOTTA), red(Blocks.DYED_TERRACOTTA), red(Blocks.DYED_TERRACOTTA), Blocks.PLAYER_HEAD, red(Blocks.WOOL))
	}),
	;

	/** Resolved lazily: blocks exist only once Minecraft bootstrapped its registries. */
	val column: List<Block?> by lazy(columnOf)

	val anchor: Block get() = column[anchorIndex] ?: error("$name has no anchor block")

	/** The marker of this structure when its anchor block at [x], [y], [z] has the full column around it; else null. */
	fun matchAt(reader: ChBlockReader, x: Int, y: Int, z: Int): BlockPos? {
		val bottom = y - anchorIndex
		if (!quarter.contains(x, bottom, z)) return null
		val blocks = column
		for (index in blocks.indices) {
			if (index == anchorIndex) continue
			val expected = blocks[index] ?: continue
			val state = reader.state(x, bottom + index, z)
			val matches = if (expected === Blocks.AIR) state.isAir else state.block === expected
			if (!matches) return null
		}
		return BlockPos(x + offsetX, bottom + offsetY, z + offsetZ)
	}

	companion object {
		/** Structures by their anchor block, for the per-block lookup of the scan. */
		val byAnchor: Map<Block, List<ChStructure>> by lazy {
			val map = IdentityHashMap<Block, MutableList<ChStructure>>()
			for (structure in entries) map.getOrPut(structure.anchor) { ArrayList(1) } += structure
			map
		}
	}
}

/** The Golden Dragon nest's eggs, Fairy Grotto glass and Worm Fishing lava. */
object ChScanRules {
	val MAGENTA_GLASS: Block get() = Blocks.STAINED_GLASS.pick(DyeColor.MAGENTA)
	val MAGENTA_GLASS_PANE: Block get() = Blocks.STAINED_GLASS_PANE.pick(DyeColor.MAGENTA)

	fun isGrottoGlass(block: Block): Boolean = block === MAGENTA_GLASS || block === MAGENTA_GLASS_PANE

	/** Magenta glass counts for a Fairy Grotto outside the Crystal Nucleus, which has its own magenta decoration. */
	fun isGrottoPosition(x: Int, y: Int, z: Int): Boolean = !ChQuarter.NUCLEUS.contains(x, y, z)

	/** Grotto glass within this horizontal distance of a known grotto belongs to it. */
	const val GROTTO_RADIUS = 80

	/** Worm Fishing: open lava above y 63 in the Precursor Remnants and the Goblin Holdout's eastern edge. */
	fun isWormRegion(x: Int, y: Int, z: Int): Boolean = y > WORM_MIN_Y && ((x >= 564 && z >= 513) || (x >= 513 && z >= 564))

	/** Whether any block of the section from [minY] (16 high) at chunk [chunkX], [chunkZ] lies in the Worm Fishing region. */
	fun sectionMayHoldWorm(chunkX: Int, chunkZ: Int, minY: Int): Boolean {
		if (minY + 15 <= WORM_MIN_Y) return false
		val maxX = chunkX * 16 + 15
		val maxZ = chunkZ * 16 + 15
		return (maxX >= 564 && maxZ >= 513) || (maxX >= 513 && maxZ >= 564)
	}

	/** A player head belongs to the Golden Dragon nest when it is 3..5 above the [dragon] marker and within 20 blocks. */
	fun isDragonEgg(dragon: BlockPos, x: Int, y: Int, z: Int): Boolean {
		val dx = x - dragon.x
		val dy = y - dragon.y
		val dz = z - dragon.z
		return dy in 3..5 && dx * dx + dz * dz < 400
	}

	/** "<1%" for a few broken blocks, so an untouched layer stays the only "0%". */
	fun percentText(broken: Int, total: Int): String {
		if (total <= 0) return "?"
		val percent = broken * 100.0 / total
		return if (broken in 1 until total && percent < 1.0) "<1%" else "${percent.roundToInt()}%"
	}

	private const val WORM_MIN_Y = 63
}

/** Running counts of one pass over the Mines of Divan gold field, filled chunk by chunk. */
class HardstoneTally {
	/** Columns of the field that hold gold in the lowest layers; [broken] of them have no hardstone under the field. */
	var cells = 0
	var broken = 0
	private val lowestGold = IntArray(MinesOfDivan.SEARCH_HEIGHT)
	private var searchFrom = 0

	fun begin(goldY: Int) {
		cells = 0
		broken = 0
		lowestGold.fill(0)
		searchFrom = goldY
	}

	internal fun count(lowestY: Int, holeBelowField: Boolean) {
		cells++
		if (holeBelowField) broken++
		lowestGold[lowestY - searchFrom]++
	}

	/** The height most columns' lowest gold sits at, or null before any gold was seen. */
	fun goldY(): Int? {
		var best = -1
		for (index in lowestGold.indices) if (lowestGold[index] > 0 && (best < 0 || lowestGold[index] > lowestGold[best])) best = index
		return if (best < 0) null else searchFrom + best
	}
}

/**
 * The Mines of Divan gold field: 99x99 blocks of gold at a fixed offset from the [ChStructure.DIVAN] marker (the same
 * in both lobbies measured), with a layer of hardstone directly under its lowest gold layer.
 */
object MinesOfDivan {
	/** Where the lowest gold layer is expected (y64 in both lobbies measured); [HardstoneTally.goldY] confirms it. */
	fun expectedGoldY(marker: BlockPos): Int = marker.y - GOLD_BELOW_MARKER

	/** The chunks the gold field lies in, as `ChunkPos.pack` keys. */
	fun fieldChunks(marker: BlockPos): List<Long> {
		val chunks = ArrayList<Long>()
		for (chunkX in ((marker.x + FIELD_MIN) shr 4)..((marker.x + FIELD_MAX) shr 4)) {
			for (chunkZ in ((marker.z + FIELD_MIN) shr 4)..((marker.z + FIELD_MAX) shr 4)) chunks += ChunkPos.pack(chunkX, chunkZ)
		}
		return chunks
	}

	/**
	 * Adds the field's columns inside chunk [chunkX], [chunkZ] to [tally]: a column counts when it holds gold within
	 * [SEARCH_HEIGHT] blocks from [goldY] up (corridors, walls and fully mined columns do not), and is broken unless the
	 * block at `goldY - 1` under it is still Hard Stone or an ore ([holdsGold]); what lies deeper does not matter.
	 */
	fun measureChunk(reader: ChBlockReader, marker: BlockPos, goldY: Int, chunkX: Int, chunkZ: Int, tally: HardstoneTally) {
		val minX = maxOf(marker.x + FIELD_MIN, chunkX shl 4)
		val maxX = minOf(marker.x + FIELD_MAX, (chunkX shl 4) + 15)
		val minZ = maxOf(marker.z + FIELD_MIN, chunkZ shl 4)
		val maxZ = minOf(marker.z + FIELD_MAX, (chunkZ shl 4) + 15)
		for (x in minX..maxX) for (z in minZ..maxZ) {
			var lowest = -1
			for (y in goldY until goldY + SEARCH_HEIGHT) {
				if (reader.state(x, y, z).block === Blocks.GOLD_BLOCK) {
					lowest = y
					break
				}
			}
			if (lowest < 0) continue
			tally.count(lowest, !holdsGold(reader.state(x, goldY - 1, z)))
		}
	}

	/** One whole pass over the field, only over the chunks that are [loaded]. */
	fun measure(reader: ChBlockReader, marker: BlockPos, goldY: Int, loaded: (chunkX: Int, chunkZ: Int) -> Boolean): HardstoneTally {
		val tally = HardstoneTally().also { it.begin(goldY) }
		for (key in fieldChunks(marker)) {
			val chunkX = ChunkPos.getX(key)
			val chunkZ = ChunkPos.getZ(key)
			if (loaded(chunkX, chunkZ)) measureChunk(reader, marker, goldY, chunkX, chunkZ, tally)
		}
		return tally
	}

	/**
	 * Whether a player at [x], [y], [z] stands in the Mines of Divan: above its gold field, from the holes dug under it
	 * up to the height of its walls' ceiling (y84..92 in lobby 1332), so players tunnelling above its roof do not count.
	 */
	fun contains(marker: BlockPos, x: Double, y: Double, z: Double): Boolean =
		x >= marker.x + FIELD_MIN && x < marker.x + FIELD_MAX + 1 &&
			z >= marker.z + FIELD_MIN && z < marker.z + FIELD_MAX + 1 &&
			y >= expectedGoldY(marker) - PLAYERS_BELOW_GOLD && y < marker.y + PLAYERS_ABOVE_MARKER

	/** Whether the player is in or next to the field, where the players in it are worth counting. */
	fun seesPlayersIn(marker: BlockPos, x: Double, z: Double): Boolean =
		x >= marker.x + FIELD_MIN - PLAYER_SIGHT_MARGIN && x < marker.x + FIELD_MAX + 1 + PLAYER_SIGHT_MARGIN &&
			z >= marker.z + FIELD_MIN - PLAYER_SIGHT_MARGIN && z < marker.z + FIELD_MAX + 1 + PLAYER_SIGHT_MARGIN

	/**
	 * Whether the block under the gold still holds it: Crystal Hollows Hard Stone (stone, gray wool, cyan terracotta) or
	 * an ore there (vanilla ores, gemstones, Mithril, obsidian). Air, cobblestone and anything else count as broken.
	 */
	fun holdsGold(state: BlockState): Boolean {
		val block = state.block
		return block === Blocks.STONE || block === GRAY_WOOL || block === CYAN_TERRACOTTA ||
			HypixelOres.familyOn(block, IslandType.CRYSTAL_HOLLOWS, glacite = false) != null
	}

	/** "no players seen", "1 player seen", "3 players seen": players beyond the tracking range are not loaded. */
	fun playersText(count: Int): String = when (count) {
		0 -> "no players seen"
		1 -> "1 player seen"
		else -> "$count players seen"
	}

	/** Gold piles reach higher, but the lowest gold of a column sits within this many blocks of the floor. */
	const val SEARCH_HEIGHT = 4

	/** Measured in two lobbies: Shizo's marker 28 above the lowest gold layer, the field 45 west/north and 53 east/south of it. */
	private const val GOLD_BELOW_MARKER = 28
	private const val FIELD_MIN = -45
	private const val FIELD_MAX = 53
	private val GRAY_WOOL: Block = Blocks.WOOL.pick(DyeColor.GRAY)
	private val CYAN_TERRACOTTA: Block = Blocks.DYED_TERRACOTTA.pick(DyeColor.CYAN)
	private const val PLAYERS_BELOW_GOLD = 8
	private const val PLAYERS_ABOVE_MARKER = 4
	private const val PLAYER_SIGHT_MARGIN = 16
}

private fun red(collection: ColorCollection<Block>): Block = collection.pick(DyeColor.RED)

private fun dyed(collection: ColorCollection<Block>, color: DyeColor): Block = collection.pick(color)

// Shizo's colours per kind of place: gold for the crystal places, green and purple for the mob and NPC spots.
private const val GOLD = 0xFFAA00
private const val GREEN = 0x55FF55
private const val PURPLE = 0xAA00AA
private const val WHITE = 0xFFFFFF
