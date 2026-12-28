package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A walk to follow: the search's cell path ([Raw]) and the smoothed polyline the walker steers along. Smoothing
 * ([smooth]) keeps a cell as a waypoint only where the straight line from the previous waypoint would leave the ground a
 * body walks by itself ([WalkCells.lineWalkable], the whole body plus a margin; stairs, slopes, slabs and snow up and down
 * are that ground), and keeps both ends of every jump and drop, so a staircase of grid steps becomes one straight line and
 * the walker never zig-zags. Positions along the polyline are arc lengths ([arcs], [pointAt], [cellArc]). A climb
 * ([WalkClimb.CLIMB]), leap ([WalkLeap.LEAP]) or warp ([WalkWarp.WARP]) is a segment too, as long as what is run in its time; the
 * feet walk [walked]. Pure.
 */
internal class WalkPath private constructor(
	/** The search's cells, start first, and the kind of the move into each ([WalkCells.WALK], [WalkCells.JUMP], ...). */
	val cells: LongArray,
	val kinds: ByteArray,
	/** Feet height of every cell. */
	val feet: DoubleArray,
	/** Indices into [cells] of the polyline's points, first and last included. */
	val waypoints: IntArray,
	/** Feet height at even distances along every walked segment ([segmentKind]), by its end waypoint; null for the others. */
	private val ground: Array<DoubleArray?>,
	/** Search cost (blocks with penalties). */
	val cost: Double,
	/** The step height the way was planned with. */
	private val stepHeight: Double,
	whole: WalkPath? = null,
) {
	/** The way this one is the first part of ([walked]), or this one itself. */
	val whole: WalkPath = whole ?: this

	/** A search result before smoothing, planned with [stepHeight]. */
	class Raw(val cells: LongArray, val kinds: ByteArray, val cost: Double, val stepHeight: Double) {
		/**
		 * This way up to its last cell away from anything harmful and from lava to fall into ([LavaEdges.harms]), or where the
		 * whole way leads along that, at least away from what is harmful ([WalkCells.nearHarm]). Null when only its start is:
		 * better stay there. All of it when no cell is: better go on than stay.
		 */
		fun endAwayFromHarm(world: WarpCells): Raw? {
			val lava = LavaEdges(world)
			val safe = cells.indices.lastOrNull { !lava.harms(cells[it]) } ?: 0
			return when (val end = if (safe > 0) safe else cells.indices.lastOrNull { !WalkCells.nearHarm(world, cells[it]) }) {
				null, cells.size - 1 -> this
				0 -> null
				else -> Raw(cells.copyOf(end + 1), kinds.copyOf(end + 1), cost, stepHeight)
			}
		}
	}

	val start: Long get() = cells[0]
	val end: Long get() = cells[cells.size - 1]

	/** Arc length (horizontal blocks along the polyline) at every waypoint. */
	val arcs = DoubleArray(waypoints.size).also {
		for (i in 1 until it.size) it[i] = it[i - 1] + if (isOwn(waypoints[i])) stepLength(waypoints[i]) else horizontal(cells[waypoints[i - 1]], cells[waypoints[i]])
	}

	/** Index of the first cell a climb or leap leads to; past the last one when there is none. */
	val ownAt: Int = (1 until cells.size).firstOrNull(::isOwn) ?: cells.size

	/** Index of the last cell up to [index] that a climb or leap leads to; 0 when there is none. */
	fun ownBefore(index: Int): Int = (index downTo 1).firstOrNull(::isOwn) ?: 0

	/** The move into cell [index] is no walk: [ClimbDrive] or [LeapDrive] has the keys over it, or it is a warp. */
	private fun isOwn(index: Int): Boolean = kindAt(index).let { it == WalkClimb.CLIMB || it == WalkLeap.LEAP || it == WalkWarp.WARP }

	/** Between the cells [from] and [to] the feet climb, leap or drop. */
	fun movesBetween(from: Int, to: Int): Boolean = (from + 1..to).any { isOwn(it) || kindAt(it) == WalkCells.DROP }

	/**
	 * Ticks a run up to every cell takes longer than straight on over level ground: for its steps, drops and slow floors as the search
	 * counts them ([WalkSearch.stepCost], [WalkCells.slowness]) and for its bends ([BEND_TICKS]).
	 */
	fun slowed(world: WarpCells, physics: WalkPhysics): DoubleArray {
		val slowed = DoubleArray(cells.size)
		for (index in 1 until cells.size) {
			if (isOwn(index) || kindAt(index) == LiquidCells.SWIM) continue
			val length = stepLength(index)
			val rise = WalkCells.feetY(world, cells[index]) - feet[index - 1]
			slowed[index] = (WalkSearch.stepCost(length, kindAt(index), rise, WalkCells.stair(world, cells[index]), physics) - length + WalkCells.slowness(world, cells[index])) / physics.runSpeed
		}
		for (point in 1 until waypoints.size - 1) slowed[waypoints[point]] += bend(point) * BEND_TICKS * physics.runSpeed
		for (index in 1 until cells.size) slowed[index] += slowed[index - 1]
		return slowed
	}

	/** Degrees the way turns at waypoint [index], none where a climb or leap begins or ends. */
	private fun bend(index: Int): Double {
		if (isOwn(waypoints[index]) || isOwn(waypoints[index + 1])) return 0.0
		val x = pointX(index)
		val z = pointZ(index)
		val before = EtherwarpRays.yawOf(x - pointX(index - 1), z - pointZ(index - 1))
		return abs(Mth.wrapDegrees(EtherwarpRays.yawOf(pointX(index + 1) - x, pointZ(index + 1) - z) - before)).toDouble()
	}

	/** Length (blocks) of the move into cell [index]. */
	fun stepLength(index: Int): Double =
		when (kinds[index].toInt()) {
			WalkClimb.CLIMB -> WalkClimb.length(BlockPos.getY(cells[index - 1]), BlockPos.getY(cells[index]))
			WalkLeap.LEAP -> WalkLeap.length(cells[index - 1], cells[index])
			WalkWarp.WARP -> WalkWarp.LENGTH
			else -> horizontal(cells[index - 1], cells[index])
		}

	/** The way up to where its first climb or leap begins, with the same waypoints and arc lengths. */
	fun walked(): WalkPath {
		if (ownAt == cells.size) return this
		val points = waypoints.filter { it < ownAt }.toIntArray()
		return WalkPath(cells.copyOf(ownAt), kinds.copyOf(ownAt), feet.copyOf(ownAt), points, ground.copyOf(points.size), cost * ownAt / cells.size, stepHeight, this)
	}

	/** What the ground rises up to every waypoint. */
	private val rises = DoubleArray(waypoints.size).also {
		for (i in 1 until it.size) it[i] = it[i - 1] + (ground[i]?.let { heights -> rise(heights, heights.size - 1) } ?: maxOf(0.0, pointFeet(i) - pointFeet(i - 1)))
	}

	/** Horizontal length of the polyline (blocks). */
	val length: Double get() = arcs[arcs.size - 1]

	/** Horizontal length of the raw cell path (blocks). */
	val gridLength: Double by lazy {
		var total = 0.0
		for (i in 1 until cells.size) total += stepLength(i)
		total
	}

	val jumps: Int get() = kinds.count { it.toInt() == WalkCells.JUMP }
	val drops: Int get() = kinds.count { it.toInt() == WalkCells.DROP }

	/** The kind of the move into cell [index]. */
	fun kindAt(index: Int): Int = kinds[index].toInt()

	/** The kind of the polyline's segment ending at waypoint [index] (>= 1): a jump or drop segment is one cell long. */
	fun segmentKind(index: Int): Int = kinds[waypoints[index]].toInt()

	fun segmentLength(index: Int): Double = arcs[index] - arcs[index - 1]

	fun pointX(index: Int): Double = BlockPos.getX(cells[waypoints[index]]) + 0.5
	fun pointZ(index: Int): Double = BlockPos.getZ(cells[waypoints[index]]) + 0.5
	fun pointFeet(index: Int): Double = feet[waypoints[index]]

	/** Index (>= 1) of the segment arc length [arc] lies on; 0 for a path of one point. */
	fun segmentAt(arc: Double): Int {
		var low = minOf(1, waypoints.size - 1)
		var high = waypoints.size - 1
		while (low < high) {
			val middle = (low + high) / 2
			if (arcs[middle] < arc) low = middle + 1 else high = middle
		}
		return low
	}

	/** The point at arc length [arc] (kept within the path) as x, height of the ground and z into [out]. */
	fun pointAt(arc: Double, out: DoubleArray) {
		val index = segmentAt(arc)
		val t = share(index, arc)
		val from = (index - 1).coerceAtLeast(0)
		out[0] = pointX(from) + (pointX(index) - pointX(from)) * t
		out[1] = groundAt(arc)
		out[2] = pointZ(from) + (pointZ(index) - pointZ(from)) * t
	}

	/** Share (0..1) of segment [index] before arc length [arc]. */
	private fun share(index: Int, arc: Double): Double {
		if (index == 0 || segmentLength(index) < 1.0E-9) return 1.0
		return ((arc - arcs[index - 1]) / segmentLength(index)).coerceIn(0.0, 1.0)
	}

	/** Height of the ground at arc length [arc]. */
	fun groundAt(arc: Double): Double {
		val index = segmentAt(arc)
		val t = share(index, arc)
		// The edge of a jump or drop lies half way between its two cells.
		val heights = ground[index] ?: return pointFeet(if (t < 0.5) (index - 1).coerceAtLeast(0) else index)
		val at = t * (heights.size - 1)
		val low = at.toInt().coerceAtMost(heights.size - 2)
		return heights[low] + (heights[low + 1] - heights[low]) * (at - low)
	}

	/** Mean height of the ground over the [SLOPE_SPAN] blocks around arc length [arc]: how a slope runs, without its steps. */
	fun slopeAt(arc: Double): Double = (-SLOPE_SAMPLES..SLOPE_SAMPLES).sumOf { groundAt(arc + SLOPE_SPAN / 2 * it / SLOPE_SAMPLES) } / (2 * SLOPE_SAMPLES + 1)

	/** The lowest ground of segment [index] (>= 1). */
	fun lowestGround(index: Int): Double = ground[index]?.min() ?: minOf(pointFeet(index - 1), pointFeet(index))

	/** The deepest drop from segment [index] on, in cells. */
	fun deepestDrop(index: Int): Int =
		(maxOf(index, 1) until waypoints.size).filter { segmentKind(it) == WalkCells.DROP }
			.maxOfOrNull { BlockPos.getY(cells[waypoints[it - 1]]) - BlockPos.getY(cells[waypoints[it]]) } ?: 0

	/** From cell [from] on the last one before a drop the feet could not step back up, or the end of the way. */
	fun returnsUntil(from: Int): Int =
		(from + 1 until cells.size).firstOrNull { oneWay(kinds[it].toInt(), cells[it - 1], cells[it]) }?.let { it - 1 } ?: (cells.size - 1)

	/** The highest ground between arc lengths [from] and [to]. */
	fun highestGround(from: Double, to: Double): Double = (0..((to - from) / WalkCells.LINE_STEP).toInt() + 1).maxOf { groundAt(minOf(to, from + it * WalkCells.LINE_STEP)) }

	/** The lowest ground between arc lengths [from] and [to]. */
	fun lowestGround(from: Double, to: Double): Double = (0..((to - from) / WalkCells.LINE_STEP).toInt() + 1).minOf { groundAt(minOf(to, from + it * WalkCells.LINE_STEP)) }

	/** What the ground of the way rises between arc lengths [from] and [to], all rises added up. */
	fun climb(from: Double, to: Double): Double = risen(to) - risen(from)

	private fun risen(arc: Double): Double {
		val index = segmentAt(arc)
		if (index == 0) return 0.0
		val t = share(index, arc)
		val heights = ground[index] ?: return rises[index - 1] + if (t < 0.5) 0.0 else rises[index] - rises[index - 1]
		val at = t * (heights.size - 1)
		val low = at.toInt().coerceAtMost(heights.size - 2)
		return rises[index - 1] + rise(heights, low) + maxOf(0.0, heights[low + 1] - heights[low]) * (at - low)
	}

	/** The walk climbs a step higher than vanilla's (one of the Autostep talisman's) within [blocks] after arc length [arc]. */
	fun highStepWithin(arc: Double, blocks: Double): Boolean =
		(0..(blocks / WalkCells.LINE_STEP).toInt()).any {
			val at = arc + it * WalkCells.LINE_STEP
			groundAt(at + STEP_SPAN) - groundAt(at) > WalkCells.STEP_HEIGHT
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
		return Math.round(waypoints[segment - 1] + (waypoints[segment] - waypoints[segment - 1]) * share(segment, arc)).toInt()
	}

	/** The rest of this path from cell [from] on, e.g. after an etherwarp onto that cell. */
	fun tail(cells: WarpCells, from: Int): WalkPath {
		val index = from.coerceIn(0, this.cells.size - 1)
		val kinds = kinds.copyOfRange(index, this.cells.size)
		kinds[0] = WalkCells.WALK.toByte()
		val share = if (this.cells.size > 1) (this.cells.size - index).toDouble() / this.cells.size else 1.0
		val rest = Raw(this.cells.copyOfRange(index, this.cells.size), kinds, cost * share, stepHeight)
		return pulled(cells, rest, feet.copyOfRange(index, this.cells.size), arrayListOf(0), arrayListOf(null), this, -index)
	}

	companion object {
		/** Ticks one degree of a bend takes a run of one block a tick (measured offline: at Speed 400 a corner of 90 degrees takes 4). */
		private const val BEND_TICKS = 0.04

		/** The first cell of [way] from [first] on that [other] passes too; null when they do not meet. */
		fun meeting(way: WalkPath, first: Int, other: WalkPath): Int? {
			val cells = LongOpenHashSet(other.cells)
			return (first until way.cells.size).firstOrNull { cells.contains(way.cells[it]) }
		}

		/**
		 * [way] up to its cell [index] and then [other] from that cell on, which it passes too ([meeting]). The waypoints and arc
		 * lengths of [way] stay up to shortly before the seam; only around it the line is pulled taut again. The feet are short of
		 * cell [ahead]: the segment they are on still leads there and not straight to where [other] comes back past them.
		 */
		fun joined(cells: WarpCells, way: WalkPath, index: Int, other: WalkPath, ahead: Int = 0): WalkPath {
			val rest = other.tail(cells, other.cells.lastIndexOf(way.cells[index]))
			val kinds = way.kinds.copyOf(index + 1) + rest.kinds.copyOfRange(1, rest.kinds.size)
			val feet = way.feet.copyOf(index + 1) + rest.feet.copyOfRange(1, rest.feet.size)
			val cost = way.cost * (index + 1) / way.cells.size + rest.cost
			val raw = Raw(way.cells.copyOf(index + 1) + rest.cells.copyOfRange(1, rest.cells.size), kinds, cost, rest.stepHeight)
			// A segment that could not have reached beyond the seam is what it was.
			val kept = (1 until way.waypoints.size).count { way.waypoints[it - 1] + MAX_SEGMENT <= index }
			val points = way.waypoints.take(kept + 1).toCollection(ArrayList())
			return pulled(cells, raw, feet, points, way.ground.take(kept + 1).toCollection(ArrayList()), rest, index, ahead)
		}

		/** Longest straight segment kept: the walker re-checks its line at every waypoint. */
		const val MAX_SEGMENT = 16

		private const val SLOPE_SPAN = 3.0
		private const val SLOPE_SAMPLES = 3
		/** One step rises within this many blocks; the two halves of a stair do not. */
		private const val STEP_SPAN = 0.4
		/** Carpets and a snow layer are no climb. */
		const val LEVEL = 0.2
		/** A line over slow floors is as quick as its cells up to so many blocks more: it is looked at in steps ([WalkCells.LINE_STEP]). */
		private const val AS_LONG = 0.2

		/** A move of [kind] between two cells that the feet cannot step back. */
		fun oneWay(kind: Int, from: Long, to: Long): Boolean = kind == WalkCells.DROP && BlockPos.getY(from) - BlockPos.getY(to) > 1

		/** The rises of [heights] up to index [end], added up. */
		private fun rise(heights: DoubleArray, end: Int): Double = (1..end).sumOf { maxOf(0.0, heights[it] - heights[it - 1]) }

		fun smooth(cells: WarpCells, raw: Raw): WalkPath =
			pulled(cells, raw, DoubleArray(raw.cells.size) { LiquidCells.feetY(cells, raw.cells[it]) }, arrayListOf(0), arrayListOf(null))

		/**
		 * The way of [raw] with [feet] heights whose waypoints and their ground begin with [points] and [grounds]. Each waypoint
		 * follows from the one before it alone, so once one falls on a waypoint of the smooth way [known] (whose cells are [shift]
		 * further on here) the rest of those are taken. None that begins before cell [ahead] goes beyond [shift].
		 */
		private fun pulled(
			cells: WarpCells, raw: Raw, feet: DoubleArray, points: ArrayList<Int>, grounds: ArrayList<DoubleArray?>, known: WalkPath? = null, shift: Int = 0,
			ahead: Int = 0,
		): WalkPath {
			val path = raw.cells
			val kinds = raw.kinds
			val slowness = DoubleArray(path.size) { if (it < points.last()) 0.0 else WalkCells.slowness(cells, path[it]) }
			var at = points.last()
			while (at < path.size - 1) {
				val same = known?.waypoints?.binarySearch(at - shift) ?: -1
				if (known != null && same >= 0) {
					for (i in same + 1 until known.waypoints.size) {
						points += known.waypoints[i] + shift
						grounds += known.ground[i]
					}
					break
				}
				var next = at + 1
				var ground: DoubleArray? = null
				// A jump or a drop out of the current point is its own segment, and its start cell a waypoint.
				val furthest = minOf(if (at < ahead) maxOf(shift, next) else path.size - 1, at + MAX_SEGMENT)
				if (kinds[next].toInt() == WalkCells.WALK) {
					while (next < furthest && kinds[next + 1].toInt() == WalkCells.WALK) next++
					ground = walkedGround(cells, raw, feet, slowness, at, next)
					while (ground == null && next > at + 1) ground = walkedGround(cells, raw, feet, slowness, at, --next)
				} else if (kinds[next].toInt() == LiquidCells.SWIM && LiquidCells.wet(cells, path[at])) {
					// Straight through the water; the way into it and out of it is a segment of its own.
					while (next < furthest && LiquidCells.wet(cells, path[next + 1]) && level(path[next + 1], path[at])) next++
					while (next > at + 1 && !swims(cells, path[at], path[next])) next--
				}
				points += next
				grounds += ground
				at = next
			}
			return WalkPath(path, kinds, feet, points.toIntArray(), grounds.toTypedArray(), raw.cost, raw.stepHeight)
		}

		/** The ground under the straight body line between the cells [from] and [to]; null where the feet would not walk it by themselves. */
		private fun walkedGround(cells: WarpCells, raw: Raw, feet: DoubleArray, slowness: DoubleArray, from: Int, to: Int): DoubleArray? {
			val start = raw.cells[from]
			val end = raw.cells[to]
			val ground = DoubleArrayList()
			val walked = WalkCells.lineWalkable(
				cells, BlockPos.getX(start) + 0.5, BlockPos.getZ(start) + 0.5, BlockPos.getX(end) + 0.5, BlockPos.getZ(end) + 0.5,
				BlockPos.getY(start), feet[from], BlockPos.getY(end), stepUp = raw.stepHeight, stepDown = WalkCells.SLOPE_STEP, ground = ground,
				// Straight over a step beside the way that its cells go around is no way.
				climb = (from + 1..to).sumOf { maxOf(0.0, feet[it] - feet[it - 1]) } + LEVEL,
				// Nor is one that takes longer, over soul sand they go around.
				most = (from + 1..to).sumOf { horizontal(raw.cells[it - 1], raw.cells[it]) * (1.0 + (slowness[it - 1] + slowness[it]) / 2.0) } + AS_LONG,
			)
			return if (walked) ground.toDoubleArray() else null
		}

		private fun level(a: Long, b: Long): Boolean = BlockPos.getY(a) == BlockPos.getY(b)

		private fun swims(cells: WarpCells, from: Long, to: Long): Boolean = level(from, to) &&
			LiquidCells.lineSwims(cells, BlockPos.getX(from) + 0.5, BlockPos.getZ(from) + 0.5, BlockPos.getX(to) + 0.5, BlockPos.getZ(to) + 0.5, BlockPos.getY(from))

		fun horizontal(a: Long, b: Long): Double {
			val dx = (BlockPos.getX(b) - BlockPos.getX(a)).toDouble()
			val dz = (BlockPos.getZ(b) - BlockPos.getZ(a)).toDouble()
			return sqrt(dx * dx + dz * dz)
		}
	}
}
