package de.xclipsen.ircbridge.autominer.walk

import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.math.sqrt

/**
 * A walk to follow: the search's cell path ([Raw]) and the smoothed polyline the walker steers along. Smoothing
 * ([smooth]) keeps a cell as a waypoint only where the straight line from the previous waypoint would leave standable
 * level ground ([WalkCells.lineClear], the whole body plus a margin), and keeps both ends of every jump and drop, so a
 * staircase of grid steps becomes one straight line and the walker never zig-zags. Pure.
 */
internal class WalkPath private constructor(
	/** The search's cells, start first, and the kind of the move into each ([WalkCells.WALK], [WalkCells.JUMP], ...). */
	val cells: LongArray,
	val kinds: ByteArray,
	/** Feet height of every cell. */
	val feet: DoubleArray,
	/** Indices into [cells] of the polyline's points, first and last included. */
	val waypoints: IntArray,
	/** Search cost (blocks with penalties). */
	val cost: Double,
) {
	/** A search result before smoothing. */
	class Raw(val cells: LongArray, val kinds: ByteArray, val cost: Double)

	val start: Long get() = cells[0]
	val end: Long get() = cells[cells.size - 1]

	/** Horizontal length of the polyline (blocks). */
	val length: Double by lazy {
		var total = 0.0
		for (i in 1 until waypoints.size) total += horizontal(cells[waypoints[i - 1]], cells[waypoints[i]])
		total
	}

	/** Horizontal length of the raw cell path (blocks). */
	val gridLength: Double by lazy {
		var total = 0.0
		for (i in 1 until cells.size) total += horizontal(cells[i - 1], cells[i])
		total
	}

	val jumps: Int get() = kinds.count { it.toInt() == WalkCells.JUMP }
	val drops: Int get() = kinds.count { it.toInt() == WalkCells.DROP }

	/** The kind of the polyline's segment ending at waypoint [index] (>= 1): a jump or drop segment is one cell long. */
	fun segmentKind(index: Int): Int = kinds[waypoints[index]].toInt()

	fun pointX(index: Int): Double = BlockPos.getX(cells[waypoints[index]]) + 0.5
	fun pointZ(index: Int): Double = BlockPos.getZ(cells[waypoints[index]]) + 0.5
	fun pointFeet(index: Int): Double = feet[waypoints[index]]

	/** The rest of this path from cell [from] on (smoothed again), e.g. after an etherwarp onto that cell. */
	fun tail(cells: WarpCells, from: Int): WalkPath {
		val index = from.coerceIn(0, this.cells.size - 1)
		val kinds = kinds.copyOfRange(index, this.cells.size)
		kinds[0] = WalkCells.WALK.toByte()
		val share = if (this.cells.size > 1) (this.cells.size - index).toDouble() / this.cells.size else 1.0
		return smooth(cells, Raw(this.cells.copyOfRange(index, this.cells.size), kinds, cost * share))
	}

	companion object {
		/** Longest straight segment kept: the walker re-checks its line at every waypoint. */
		const val MAX_SEGMENT = 16

		fun smooth(cells: WarpCells, raw: Raw): WalkPath {
			val path = raw.cells
			val feet = DoubleArray(path.size) { WalkCells.feetY(cells, path[it]) }
			val points = ArrayList<Int>()
			points += 0
			var at = 0
			while (at < path.size - 1) {
				var next = at + 1
				// A jump or a drop out of the current point is its own segment.
				if (raw.kinds[next].toInt() == WalkCells.WALK) {
					var candidate = minOf(path.size - 1, at + MAX_SEGMENT)
					// Only up to the first jump or drop: its start cell must stay a waypoint.
					for (i in at + 1..candidate) {
						if (raw.kinds[i].toInt() != WalkCells.WALK) {
							candidate = i - 1
							break
						}
					}
					while (candidate > at + 1) {
						if (clear(cells, path, feet, at, candidate)) break
						candidate--
					}
					next = candidate
				}
				points += next
				at = next
			}
			return WalkPath(path, raw.kinds, feet, points.toIntArray(), raw.cost)
		}

		/** Every cell from [from] to [to] has the same height, and the straight body line between them is clear. */
		private fun clear(cells: WarpCells, path: LongArray, feet: DoubleArray, from: Int, to: Int): Boolean {
			val y = BlockPos.getY(path[from])
			for (i in from + 1..to) if (BlockPos.getY(path[i]) != y) return false
			return WalkCells.lineClear(
				cells,
				BlockPos.getX(path[from]) + 0.5, BlockPos.getZ(path[from]) + 0.5,
				BlockPos.getX(path[to]) + 0.5, BlockPos.getZ(path[to]) + 0.5,
				y, feet[from],
			)
		}

		fun horizontal(a: Long, b: Long): Double {
			val dx = (BlockPos.getX(b) - BlockPos.getX(a)).toDouble()
			val dz = (BlockPos.getZ(b) - BlockPos.getZ(a)).toDouble()
			return sqrt(dx * dx + dz * dz)
		}
	}
}
