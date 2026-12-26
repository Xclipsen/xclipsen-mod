package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.sqrt

/**
 * A walk to follow: the search's cell path ([Raw]) and the smoothed polyline the walker steers along. Smoothing
 * ([smooth]) keeps a cell as a waypoint only where the straight line from the previous waypoint would leave the ground a
 * body walks by itself ([WalkCells.lineWalkable], the whole body plus a margin, slabs and snow up and down included), and
 * keeps both ends of every jump and real drop, so a staircase of grid steps becomes one straight line and the walker never
 * zig-zags. Positions along the polyline are arc lengths ([arcs], [pointAt], [cellArc]). Pure.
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
	class Raw(val cells: LongArray, val kinds: ByteArray, val cost: Double) {
		/**
		 * This way up to its last cell away from anything harmful ([WalkCells.nearHarm]). Null when only its start is: better
		 * stay there. All of it when no cell is: better go on than stay.
		 */
		fun endAwayFromHarm(world: WarpCells): Raw? = when (val end = cells.indices.lastOrNull { !WalkCells.nearHarm(world, cells[it]) }) {
			null, cells.size - 1 -> this
			0 -> null
			else -> Raw(cells.copyOf(end + 1), kinds.copyOf(end + 1), cost)
		}
	}

	val start: Long get() = cells[0]
	val end: Long get() = cells[cells.size - 1]

	/** Arc length (horizontal blocks along the polyline) at every waypoint. */
	val arcs = DoubleArray(waypoints.size).also {
		for (i in 1 until it.size) it[i] = it[i - 1] + horizontal(cells[waypoints[i - 1]], cells[waypoints[i]])
	}

	/** Horizontal length of the polyline (blocks). */
	val length: Double get() = arcs[arcs.size - 1]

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

	/** Index (>= 1) of the segment arc length [arc] lies on; 0 for a path of one point. */
	fun segmentAt(arc: Double): Int {
		var index = minOf(1, waypoints.size - 1)
		while (index < waypoints.size - 1 && arcs[index] < arc) index++
		return index
	}

	/** The point at arc length [arc] (kept within the path) as x, feet height and z into [out]. */
	fun pointAt(arc: Double, out: DoubleArray) {
		val index = segmentAt(arc)
		if (index == 0) {
			out[0] = pointX(0)
			out[1] = pointFeet(0)
			out[2] = pointZ(0)
			return
		}
		val length = arcs[index] - arcs[index - 1]
		val t = if (length < 1.0E-9) 1.0 else ((arc - arcs[index - 1]) / length).coerceIn(0.0, 1.0)
		out[0] = pointX(index - 1) + (pointX(index) - pointX(index - 1)) * t
		out[1] = pointFeet(index - 1) + (pointFeet(index) - pointFeet(index - 1)) * t
		out[2] = pointZ(index - 1) + (pointZ(index) - pointZ(index - 1)) * t
	}

	/** Arc length of cell [index]: its place on the polyline, by the share of its segment's cells before it. */
	fun cellArc(index: Int): Double {
		var segment = minOf(1, waypoints.size - 1)
		while (segment < waypoints.size - 1 && waypoints[segment] < index) segment++
		if (segment == 0) return 0.0
		val from = waypoints[segment - 1]
		val share = (index - from).toDouble() / (waypoints[segment] - from)
		return arcs[segment - 1] + (arcs[segment] - arcs[segment - 1]) * share.coerceIn(0.0, 1.0)
	}

	/** The cell nearest arc length [arc] ([cellArc]). */
	fun cellAt(arc: Double): Int {
		val segment = segmentAt(arc)
		if (segment == 0) return 0
		val length = arcs[segment] - arcs[segment - 1]
		val t = if (length < 1.0E-9) 1.0 else ((arc - arcs[segment - 1]) / length).coerceIn(0.0, 1.0)
		return Math.round(waypoints[segment - 1] + (waypoints[segment] - waypoints[segment - 1]) * t).toInt()
	}

	/** The rest of this path from cell [from] on, e.g. after an etherwarp onto that cell. */
	fun tail(cells: WarpCells, from: Int): WalkPath {
		val index = from.coerceIn(0, this.cells.size - 1)
		val kinds = kinds.copyOfRange(index, this.cells.size)
		kinds[0] = WalkCells.WALK.toByte()
		val share = if (this.cells.size > 1) (this.cells.size - index).toDouble() / this.cells.size else 1.0
		val path = this.cells.copyOfRange(index, this.cells.size)
		val feet = feet.copyOfRange(index, this.cells.size)
		return WalkPath(path, kinds, feet, waypoints(cells, path, kinds, feet, arrayListOf(0), this, -index), cost * share)
	}

	companion object {
		/** The first cell of [way] from [first] on that [other] passes too; null when they do not meet. */
		fun meeting(way: WalkPath, first: Int, other: WalkPath): Int? {
			val cells = LongOpenHashSet(other.cells)
			return (first until way.cells.size).firstOrNull { cells.contains(way.cells[it]) }
		}

		/**
		 * [way] up to its cell [index] and then [other] from that cell on, which it passes too ([meeting]). The waypoints and arc
		 * lengths of [way] stay up to shortly before the seam; only around it the line is pulled taut again.
		 */
		fun joined(cells: WarpCells, way: WalkPath, index: Int, other: WalkPath): WalkPath {
			val rest = other.tail(cells, other.cells.lastIndexOf(way.cells[index]))
			val path = way.cells.copyOf(index + 1) + rest.cells.copyOfRange(1, rest.cells.size)
			val kinds = way.kinds.copyOf(index + 1) + rest.kinds.copyOfRange(1, rest.kinds.size)
			val feet = way.feet.copyOf(index + 1) + rest.feet.copyOfRange(1, rest.feet.size)
			// A segment that could not have reached beyond the seam is what it was.
			val kept = arrayListOf(0)
			for (i in 1 until way.waypoints.size) if (way.waypoints[i - 1] + MAX_SEGMENT <= index) kept += way.waypoints[i]
			return WalkPath(path, kinds, feet, waypoints(cells, path, kinds, feet, kept, rest, index), way.cost * (index + 1) / way.cells.size + rest.cost)
		}

		/** Longest straight segment kept: the walker re-checks its line at every waypoint. */
		const val MAX_SEGMENT = 16

		fun smooth(cells: WarpCells, raw: Raw): WalkPath {
			val path = raw.cells
			val feet = DoubleArray(path.size) { WalkCells.feetY(cells, path[it]) }
			// Off a low floor such as four snow layers the search drops to the next cell; the feet just step down.
			val kinds = raw.kinds.copyOf()
			for (i in 1 until path.size) {
				if (kinds[i].toInt() == WalkCells.DROP && feet[i - 1] - feet[i] <= WalkCells.STEP_HEIGHT) kinds[i] = WalkCells.WALK.toByte()
			}
			return WalkPath(path, kinds, feet, waypoints(cells, path, kinds, feet, arrayListOf(0)), raw.cost)
		}

		/**
		 * Goes on from the last of [points] to the end of [path]. Each waypoint follows from the one before it alone, so once one
		 * falls on a waypoint of the smooth way [known] (whose cells are [shift] further on here) the rest of those are taken.
		 */
		private fun waypoints(
			cells: WarpCells, path: LongArray, kinds: ByteArray, feet: DoubleArray, points: ArrayList<Int>, known: WalkPath? = null, shift: Int = 0,
		): IntArray {
			var at = points.last()
			while (at < path.size - 1) {
				val same = known?.waypoints?.binarySearch(at - shift) ?: -1
				if (known != null && same >= 0) {
					for (i in same + 1 until known.waypoints.size) points += known.waypoints[i] + shift
					break
				}
				var next = at + 1
				// A jump or a drop out of the current point is its own segment.
				if (kinds[next].toInt() == WalkCells.WALK) {
					var candidate = minOf(path.size - 1, at + MAX_SEGMENT)
					// Only up to the first jump or drop: its start cell must stay a waypoint.
					for (i in at + 1..candidate) {
						if (kinds[i].toInt() != WalkCells.WALK) {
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
			return points.toIntArray()
		}

		/** The straight body line between the cells [from] and [to] stays on ground the feet walk by themselves. */
		private fun clear(cells: WarpCells, path: LongArray, feet: DoubleArray, from: Int, to: Int): Boolean =
			WalkCells.lineWalkable(
				cells,
				BlockPos.getX(path[from]) + 0.5, BlockPos.getZ(path[from]) + 0.5,
				BlockPos.getX(path[to]) + 0.5, BlockPos.getZ(path[to]) + 0.5,
				BlockPos.getY(path[from]), feet[from], BlockPos.getY(path[to]),
			)

		fun horizontal(a: Long, b: Long): Double {
			val dx = (BlockPos.getX(b) - BlockPos.getX(a)).toDouble()
			val dz = (BlockPos.getZ(b) - BlockPos.getZ(a)).toDouble()
			return sqrt(dx * dx + dz * dz)
		}
	}
}
