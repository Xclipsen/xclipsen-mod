package de.xclipsen.ircbridge

import net.minecraft.core.BlockPos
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

/** The Mines of Divan gold room and the Golden Dragon nest's eggs, Fairy Grotto glass and Worm Fishing lava. */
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

/** The connected [slabs] of a flood fill and the [room] they form, if any. */
data class FloorFill(val slabs: Int, val room: MinesOfDivanRoom?)

/**
 * The Mines of Divan gold room: a 26x26 floor of smooth stone slabs with about 940 gold blocks in four layers on it and
 * hardstone below. It is the same template in every lobby, only at another height; a gold block standing on a slab in
 * the Mithril Deposits is the anchor, the connected slab floor gives the room.
 */
data class MinesOfDivanRoom(val minX: Int, val floorY: Int, val minZ: Int, val maxX: Int, val maxZ: Int) {
	/** The lowest gold layer, the height players mine at (the Bal buff needs y 64 or below). */
	val goldY: Int get() = floorY + 1
	val center: BlockPos get() = BlockPos((minX + maxX) / 2, goldY, (minZ + maxZ) / 2)
	val hardstoneCells: Int get() = (maxX - minX + 1) * (maxZ - minZ + 1)

	fun contains(x: Int, z: Int): Boolean = x in minX..maxX && z in minZ..maxZ

	/** How many blocks of the hardstone layer directly under the floor are dug out (air). */
	fun brokenHardstone(reader: ChBlockReader): Int {
		val y = floorY - 1
		var broken = 0
		for (x in minX..maxX) for (z in minZ..maxZ) {
			if (reader.state(x, y, z).isAir) broken++
		}
		return broken
	}

	companion object {
		/** True for a gold block at [x], [y], [z] that stands on the slab floor of a gold room. */
		fun isAnchor(reader: ChBlockReader, x: Int, y: Int, z: Int): Boolean =
			ChQuarter.MITHRIL.contains(x, y, z) && !ChQuarter.NUCLEUS.contains(x, y, z) &&
				reader.state(x, y - 1, z).block === Blocks.SMOOTH_STONE_SLAB

		/** The room whose slab floor at [floorY] contains [x], [z], or null (see [fillFloor]). */
		fun locate(reader: ChBlockReader, x: Int, floorY: Int, z: Int): MinesOfDivanRoom? = fillFloor(reader, x, floorY, z).room

		/**
		 * A flood fill over the slabs connected to [x], [z] at [floorY]. Its room is null when they do not form a
		 * room-sized floor, for example while part of the room is not loaded yet (unloaded blocks read as air).
		 */
		fun fillFloor(reader: ChBlockReader, x: Int, floorY: Int, z: Int): FloorFill {
			if (reader.state(x, floorY, z).block !== Blocks.SMOOTH_STONE_SLAB) return FloorFill(0, null)
			val visited = HashSet<Long>()
			val queue = ArrayDeque<Long>()
			val start = BlockPos.asLong(x, floorY, z)
			visited += start
			queue += start
			var minX = x
			var maxX = x
			var minZ = z
			var maxZ = z
			while (queue.isNotEmpty()) {
				val packed = queue.removeFirst()
				val cx = BlockPos.getX(packed)
				val cz = BlockPos.getZ(packed)
				minX = minOf(minX, cx)
				maxX = maxOf(maxX, cx)
				minZ = minOf(minZ, cz)
				maxZ = maxOf(maxZ, cz)
				for (direction in 0 until 4) {
					val nx = cx + DX[direction]
					val nz = cz + DZ[direction]
					if (nx - x !in -MAX_REACH..MAX_REACH || nz - z !in -MAX_REACH..MAX_REACH) continue
					val next = BlockPos.asLong(nx, floorY, nz)
					if (next in visited || reader.state(nx, floorY, nz).block !== Blocks.SMOOTH_STONE_SLAB) continue
					visited += next
					if (visited.size > MAX_FLOOR_SLABS) return FloorFill(visited.size, null)
					queue += next
				}
			}
			val width = maxX - minX + 1
			val depth = maxZ - minZ + 1
			if (width !in ROOM_SIZE || depth !in ROOM_SIZE || visited.size < MIN_FLOOR_SLABS) return FloorFill(visited.size, null)
			return FloorFill(visited.size, MinesOfDivanRoom(minX, floorY, minZ, maxX, maxZ))
		}

		/** The template measures 26x26 with 589 connected slabs; a little slack for slabs at the edge. */
		private val ROOM_SIZE = 22..30
		private const val MIN_FLOOR_SLABS = 400
		private const val MAX_FLOOR_SLABS = 1200
		private const val MAX_REACH = 40
		private val DX = intArrayOf(1, -1, 0, 0)
		private val DZ = intArrayOf(0, 0, 1, -1)
	}
}

private fun red(collection: ColorCollection<Block>): Block = collection.pick(DyeColor.RED)

private fun dyed(collection: ColorCollection<Block>, color: DyeColor): Block = collection.pick(color)

// Shizo's colours per kind of place: gold for the crystal places, green and purple for the mob and NPC spots.
private const val GOLD = 0xFFAA00
private const val GREEN = 0x55FF55
private const val PURPLE = 0xAA00AA
private const val WHITE = 0xFFFFFF
