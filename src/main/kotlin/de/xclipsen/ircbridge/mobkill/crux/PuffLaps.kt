package de.xclipsen.ircbridge.mobkill.crux

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.WalkSearch
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The laps under which the Puffs appear: round and round as high up as there is room, only over cells with no edge near them, as below the Mountaintop
 * there is nothing. Pure.
 */
internal object PuffLaps {
	/** The next cell of a lap for feet that ran over [track]; null when there is no room without an edge. Runs on the planner's thread. */
	fun next(search: WalkSearch, cells: WarpCells, track: List<Pair<Double, Double>>): Long? {
		val safe = LongOpenHashSet()
		val byHeight = TreeMap<Int, Int>()
		search.forEachSettled { cell, cost ->
			if (cost > SURVEY_WAY || nearEdge(cells, cell)) return@forEachSettled
			safe.add(cell)
			byHeight.merge(BlockPos.getY(cell), 1, Int::plus)
		}
		if (safe.isEmpty()) return null
		// The higher, the more of them; but a lap needs room.
		val floor = byHeight.keys.sortedDescending().firstOrNull { top -> byHeight.subMap(top - BAND, true, top, true).values.sum() >= ROOM }?.let { it - BAND }
		val high = if (floor == null) safe else LongOpenHashSet().also { high -> safe.forEach { cell -> if (BlockPos.getY(cell) >= floor) high.add(cell) } }
		return lap(search, high, track) ?: lap(search, safe, track) ?: nearest(search, safe)
	}

	/** From a ledge or a narrow path the way to the open ground goes along an edge first: straight to where it is over. */
	private fun nearest(search: WalkSearch, room: LongOpenHashSet): Long? {
		var best: Long? = null
		var least = Double.POSITIVE_INFINITY
		room.forEach { cell ->
			val cost = search.costOf(cell)
			if (cost >= LEAVE && cost < least) {
				least = cost
				best = cell
			}
		}
		return best
	}

	private fun lap(search: WalkSearch, room: LongOpenHashSet, track: List<Pair<Double, Double>>): Long? {
		if (room.isEmpty()) return null
		var x = 0.0
		var z = 0.0
		room.forEach { cell ->
			x += BlockPos.getX(cell) + 0.5
			z += BlockPos.getZ(cell) + 0.5
		}
		return RunLoop.onward(search, RunLoop.Course(track, x / room.size, z / room.size, isStrict = true), room::contains)
	}

	/** Somewhere within [EDGE_CELLS] of [cell] nothing holds a body for [DEEP] blocks down. A wall is no edge. */
	fun nearEdge(cells: WarpCells, cell: Long): Boolean {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		for (dx in -EDGE_CELLS..EDGE_CELLS) for (dz in -EDGE_CELLS..EDGE_CELLS) {
			if ((1 downTo -DEEP).none { cells.info(x + dx, y + it, z + dz).top > 0.0 }) return true
		}
		return false
	}

	/** Whether a jump at full speed from the cell [from] of a [path] lands on it: straight and level ahead, and no edge near. */
	fun canHop(cells: WarpCells, path: LongArray, from: Int): Boolean {
		val to = from + HOP_CELLS
		if (from < 0 || to > path.lastIndex) return false
		val x = BlockPos.getX(path[from]).toDouble()
		val z = BlockPos.getZ(path[from]).toDouble()
		val dx = BlockPos.getX(path[to]) - x
		val dz = BlockPos.getZ(path[to]) - z
		val length = hypot(dx, dz)
		if (length < 1.0) return false
		return (from..to).all { index ->
			val cell = path[index]
			val off = abs((BlockPos.getX(cell) - x) * dz - (BlockPos.getZ(cell) - z) * dx) / length
			BlockPos.getY(cell) == BlockPos.getY(path[from]) && off <= STRAIGHT && !nearEdge(cells, cell) && cells.info(BlockPos.getX(cell), BlockPos.getY(cell) + 2, BlockPos.getZ(cell)).top == 0.0
		}
	}

	private const val SURVEY_WAY = 36.0
	private const val LEAVE = 3.0

	/** Laps stay within so many blocks of the highest place with room for so many cells. */
	private const val BAND = 4
	private const val ROOM = 80
	const val EDGE_CELLS = 2
	private const val DEEP = 3

	/** A sprinted jump goes a good four blocks; the slide after it included. */
	const val HOP_CELLS = 7
	private const val STRAIGHT = 0.8
}
