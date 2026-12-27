package de.xclipsen.ircbridge.autominer.vein

import de.xclipsen.ircbridge.HypixelOres
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkCells
import it.unimi.dsi.fastutil.bytes.ByteArrayList
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import java.util.BitSet

/**
 * One Mithril vein by position (single thread): the exposed Mithril and Titanium joined to the block [start] over faces,
 * edges and corners, at most [RADIUS] blocks from it. [flood] collects it in slices; every block then has a fixed index.
 *
 * A block stays on the map once it was ore: mined, it only stops being alive until it is ore again ([onBlockChanged]).
 * Bedrock never joins: mined ore turns into it, but the world's own bedrock would connect nearly all veins to one.
 */
internal class VeinMap(val start: Long) {
	/** The kind of ore at a block, [NONE] for everything else. */
	fun interface Ores {
		fun kindAt(x: Int, y: Int, z: Int): Byte
	}

	private val index = Long2IntOpenHashMap().apply { defaultReturnValue(-1) }
	private val positions = LongArrayList()
	private val kinds = ByteArrayList()
	private val alive = BitSet()

	/** The flood: blocks whose neighbours were looked at, and every block looked at so far. */
	private var flooded = 0
	private val looked = LongOpenHashSet()

	var minX = Int.MAX_VALUE
		private set
	var minY = Int.MAX_VALUE
		private set
	var minZ = Int.MAX_VALUE
		private set
	var maxX = Int.MIN_VALUE
		private set
	var maxY = Int.MIN_VALUE
		private set
	var maxZ = Int.MIN_VALUE
		private set

	val size: Int get() = positions.size
	val aliveCount: Int get() = alive.cardinality()

	fun position(block: Int): Long = positions.getLong(block)
	fun kind(block: Int): Byte = kinds.getByte(block)
	fun isAlive(block: Int): Boolean = alive.get(block)

	/** The index of the vein's block at [pos], or -1. */
	fun indexOf(pos: Long): Int = index.get(pos)

	/** Another standing block of the vein touches [block] over a face, an edge or a corner. */
	fun hasNeighbour(block: Int): Boolean {
		forNeighbours(position(block)) { _, _, _, pos ->
			val other = index.get(pos)
			if (other >= 0 && alive.get(other)) return true
		}
		return false
	}

	/** Goes on from up to [budget] more blocks of the vein; true once it is complete (empty when [start] is no ore). */
	fun flood(cells: WarpCells, ores: Ores, budget: Int): Boolean {
		if (positions.isEmpty) {
			val kind = ores.kindAt(BlockPos.getX(start), BlockPos.getY(start), BlockPos.getZ(start))
			if (kind == NONE) return true
			looked.add(start)
			add(start, kind)
		}
		var left = budget
		while (flooded < positions.size && left-- > 0) {
			forNeighbours(positions.getLong(flooded++)) { x, y, z, pos ->
				if (!looked.add(pos) || !near(x, y, z)) return@forNeighbours
				val kind = ores.kindAt(x, y, z)
				if (kind != NONE && index.get(pos) < 0 && exposed(cells, x, y, z)) add(pos, kind)
			}
		}
		return flooded >= positions.size
	}

	/**
	 * The block at [pos] is now [kind]. A block of the vein comes back to life or dies; ore the map does not know (mined
	 * before the flood and grown back) joins when it touches the vein.
	 */
	fun onBlockChanged(pos: Long, kind: Byte, cells: WarpCells) {
		val block = index.get(pos)
		if (block >= 0) {
			alive.set(block, kind != NONE)
			if (kind != NONE) kinds.set(block, kind)
			return
		}
		if (kind == NONE) return
		val x = BlockPos.getX(pos)
		val y = BlockPos.getY(pos)
		val z = BlockPos.getZ(pos)
		if (!near(x, y, z)) return
		var touches = false
		forNeighbours(pos) { _, _, _, neighbour -> if (index.get(neighbour) >= 0) touches = true }
		if (touches && exposed(cells, x, y, z)) add(pos, kind)
	}

	private fun add(pos: Long, kind: Byte) {
		val x = BlockPos.getX(pos)
		val y = BlockPos.getY(pos)
		val z = BlockPos.getZ(pos)
		index.put(pos, positions.size)
		alive.set(positions.size)
		positions.add(pos)
		kinds.add(kind)
		minX = minOf(minX, x)
		minY = minOf(minY, y)
		minZ = minOf(minZ, z)
		maxX = maxOf(maxX, x)
		maxY = maxOf(maxY, y)
		maxZ = maxOf(maxZ, z)
	}

	private fun near(x: Int, y: Int, z: Int): Boolean {
		val dx = x - BlockPos.getX(start)
		val dy = y - BlockPos.getY(start)
		val dz = z - BlockPos.getZ(start)
		return dx * dx + dy * dy + dz * dz <= RADIUS * RADIUS
	}

	private inline fun forNeighbours(pos: Long, action: (x: Int, y: Int, z: Int, pos: Long) -> Unit) {
		val x = BlockPos.getX(pos)
		val y = BlockPos.getY(pos)
		val z = BlockPos.getZ(pos)
		for (nx in x - 1..x + 1) for (ny in y - 1..y + 1) for (nz in z - 1..z + 1) {
			if (nx != x || ny != y || nz != z) action(nx, ny, nz, BlockPos.asLong(nx, ny, nz))
		}
	}

	companion object {
		const val NONE: Byte = 0
		const val MITHRIL: Byte = 1
		const val LIGHT_BLUE: Byte = 2
		const val TITANIUM: Byte = 3

		/** How far the vein may reach from its first block. */
		const val RADIUS = 24

		private const val LIGHT_BLUE_STRENGTH = 1500

		/** A face of the block opens onto a cell the crosshair looks through. */
		private fun exposed(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
			WalkCells.passable(cells.flags(x + 1, y, z)) || WalkCells.passable(cells.flags(x - 1, y, z)) ||
				WalkCells.passable(cells.flags(x, y + 1, z)) || WalkCells.passable(cells.flags(x, y - 1, z)) ||
				WalkCells.passable(cells.flags(x, y, z + 1)) || WalkCells.passable(cells.flags(x, y, z - 1))

		/** The kind of [state] on the current island. */
		fun kindOf(state: BlockState): Byte = when (val family = HypixelOres.family(state)) {
			"mithril" -> if (HypixelOres.strength(state.block, family) >= LIGHT_BLUE_STRENGTH) LIGHT_BLUE else MITHRIL
			"titanium" -> TITANIUM
			else -> NONE
		}
	}
}
