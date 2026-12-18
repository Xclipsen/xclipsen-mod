package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The walk profile of a plan request ([TravelPlanRequest.walkProfile], [TravelExecutor.Options.walkProfile]).
 *
 * [CAREFUL] (the default) walks cell by cell and stops pressing forward wherever the coast could leave the cells the
 * planner checked ([WalkModel.forward]); the Hideonleaf bot and the planner benchmark use it. [FOLLOW] walks the
 * string-pulled legs of a [FollowWalk]: it steers at a look-ahead point, keeps forward through turns and brakes only
 * before a harmful drop (decision 24 in docs/spot-farming.md).
 */
internal enum class WalkProfile { CAREFUL, FOLLOW }

/**
 * One walk run of a [WalkProfile.FOLLOW] plan, string-pulled into long legs on the planner thread ([FollowWalks.build]),
 * with the allowances the executor's walk keeps to: [corridor] (where the 0.6-wide body may walk, legs and cut corners
 * alike), [coast] (where momentum may carry the feet without harm) and per waypoint the corner [cut] and the [brake]
 * mark. Immutable; shipped in [TravelPlan.followWalks].
 */
internal class FollowWalk(
	/** Index of the run's first WALK step in the plan, and one past its last. */
	val firstStep: Int,
	val endStep: Int,
	/** Waypoints (feet x, z), the first the run's start; the legs run between consecutive ones. */
	val xs: DoubleArray,
	val zs: DoubleArray,
	/** Per waypoint: the index of its walk cell in the run (-1 for the start). */
	val cellIndex: IntArray,
	/** Per waypoint: how far before and after it the walk may cut the corner (blocks; 0 at the ends and where none is safe). */
	val cut: DoubleArray,
	/** Per waypoint: a harmful drop (a fall of more than 3 blocks, lava, void) lies within the coast past it. */
	val brake: BooleanArray,
	/** Columns ([WalkModel.column]) the body may walk through: the legs' corridors and the cut corners. */
	val corridor: LongOpenHashSet,
	/** Columns the feet may coast into without harm (the corridor included): walls, ground at most 3 blocks lower, water. */
	val coast: LongOpenHashSet,
) {
	val size: Int
		get() = xs.size

	/** Arc length of the polyline at each waypoint. */
	val arc = DoubleArray(xs.size).also {
		for (i in 1 until xs.size) it[i] = it[i - 1] + distance(xs[i - 1], zs[i - 1], xs[i], zs[i])
	}

	val length: Double
		get() = arc[arc.size - 1]

	/** Whether the feet centre at ([x], [z]) is in a column the walk may coast into. */
	fun coasts(x: Double, z: Double): Boolean = coast.contains(WalkModel.column(floor(x).toInt(), floor(z).toInt()))

	/**
	 * Whether the body (half width [FollowWalks.BODY_HALF]) going straight from ([ax], [az]) to ([bx], [bz]) stays in
	 * the [corridor].
	 */
	fun corridorClear(ax: Double, az: Double, bx: Double, bz: Double): Boolean {
		val length = distance(ax, az, bx, bz)
		val samples = max(1, Math.ceil(length / FollowWalks.SAMPLE).toInt())
		for (i in 0..samples) {
			val t = i.toDouble() / samples
			val x = ax + (bx - ax) * t
			val z = az + (bz - az) * t
			for (corner in 0 until 4) {
				val cx = floor(x + if (corner and 1 == 0) -FollowWalks.BODY_HALF else FollowWalks.BODY_HALF).toInt()
				val cz = floor(z + if (corner and 2 == 0) -FollowWalks.BODY_HALF else FollowWalks.BODY_HALF).toInt()
				if (!corridor.contains(WalkModel.column(cx, cz))) return false
			}
		}
		return true
	}

	companion object {
		fun distance(ax: Double, az: Double, bx: Double, bz: Double): Double {
			val dx = bx - ax
			val dz = bz - az
			return sqrt(dx * dx + dz * dz)
		}
	}
}

/** The terrain rules of the search that planned the walk ([RouteSearch.followTerrain]): the same cells, blocks and no-go columns. */
internal interface FollowTerrain {
	/** The feet stand in (x, y, z): passable for the body, support below, not blocked, not a no-go column. */
	fun standable(x: Int, y: Int, z: Int): Boolean

	/** No water at the feet or the head. */
	fun dry(x: Int, y: Int, z: Int): Boolean

	/** Coasting feet that reach (x, y, z) stay up: a wall, a step, ground at most one block lower ([RouteSearch]). */
	fun coastHolds(x: Int, y: Int, z: Int): Boolean

	fun flags(x: Int, y: Int, z: Int): Int
}

/**
 * Builds the [FollowWalk]s of a FOLLOW plan from its steps (planner thread). Each walk run is pulled into the longest
 * straight legs whose body corridor ([BODY_HALF] to each side, sampled every [SAMPLE]) stays on standable dry columns
 * of the run's levels: level, or one block down at a time. Rises, drops of more than a block and water cells are legs
 * of their own (the walk jumps, steps up or swims there as on the cell path). Around each corner the walk may cut up
 * to [cut] blocks where every chord of that triangle passes the same test; the columns beside the corridor and within
 * the speed-scaled coast distance of each corner and of the end are classified: holding (a wall, ground at most a
 * block lower), harmless (a drop of at most 3 blocks onto ground, water) or harmful (a longer fall, lava, void,
 * unknown). Harmful columns stay out of [FollowWalk.coast]; one in the overshoot past a corner sets its brake mark.
 */
internal object FollowWalks {
	/** Half the body width (0.3) plus a margin. */
	const val BODY_HALF = 0.35

	/** Sample spacing along a leg (blocks): below the body width, so no column is skipped. */
	const val SAMPLE = 0.2

	/** Longest leg: a few dozen blocks, so a corridor test stays cheap. */
	const val MAX_LEG = 24.0

	/** Largest corner cut (blocks before and after a waypoint) and its step. */
	const val MAX_CUT = 3.0
	private const val CUT_STEP = 0.25
	/** Spacing of the chords that cover a cut corner's triangle: below the body width. */
	private const val CHORD_SPACING = 0.5

	/** Consecutive failed leg tests before the pull stops extending a leg. */
	private const val PULL_MISSES = 3

	/** A fall of more than this many blocks is harmful (fall damage starts above 3). */
	const val HARMLESS_DROP = 3

	/** The coast distance the planner checks: the coast of a sprinting run plus one tick of forward, and a margin. */
	fun coastReach(walkSpeed: Double): Double = WalkModel.COAST_FACTOR * TravelTiming.sprintBlocksPerTick(walkSpeed) + 0.5

	/**
	 * The follow walks of [steps], planned from [startCell] with the feet at ([startX], [startZ]); [reach] is the coast
	 * distance ([coastReach]).
	 */
	fun build(terrain: FollowTerrain, steps: List<TravelStep>, startCell: Long, startX: Double, startZ: Double, reach: Double): List<FollowWalk> {
		val walks = ArrayList<FollowWalk>()
		var index = 0
		while (index < steps.size) {
			if (steps[index].kind != TravelStepKind.WALK) {
				index++
				continue
			}
			val first = index
			while (index < steps.size && steps[index].kind == TravelStepKind.WALK) index++
			val from = if (first == 0) startCell else steps[first - 1].to
			val fromX = if (first == 0) startX else BlockPos.getX(from) + 0.5
			val fromZ = if (first == 0) startZ else BlockPos.getZ(from) + 0.5
			val cells = LongArray(index - first + 1)
			cells[0] = from
			for (i in first until index) cells[i - first + 1] = steps[i].to
			walks += Builder(terrain, cells, fromX, fromZ, reach).build(first, index)
		}
		return walks
	}

	/** Which way a coast into a column ends ([Builder.classify]). */
	internal enum class Coast { HOLDS, HARMLESS, HARMFUL }

	private class Builder(
		private val terrain: FollowTerrain,
		/** The run's cells, its start first. */
		private val cells: LongArray,
		private val startX: Double,
		private val startZ: Double,
		private val reach: Double,
	) {
		private val corridor = LongOpenHashSet()
		private val coast = LongOpenHashSet()
		/** The walk level (feet block y) of each corridor column, for the coast classification beside it. */
		private val levelOf = Long2IntOpenHashMap()
		private val pending = LongArrayList()
		private val pendingLevels = it.unimi.dsi.fastutil.ints.IntArrayList()

		private fun x(i: Int): Double = if (i == 0) startX else BlockPos.getX(cells[i]) + 0.5
		private fun z(i: Int): Double = if (i == 0) startZ else BlockPos.getZ(cells[i]) + 0.5
		private fun y(i: Int): Int = BlockPos.getY(cells[i])

		/** The step into cell [i] can be part of a longer leg: level or one block down, and dry at both ends. */
		private fun plain(i: Int): Boolean {
			val rise = y(i) - y(i - 1)
			if (rise > 0 || rise < -1) return false
			return terrain.dry(BlockPos.getX(cells[i]), y(i), BlockPos.getZ(cells[i])) &&
				terrain.dry(BlockPos.getX(cells[i - 1]), y(i - 1), BlockPos.getZ(cells[i - 1]))
		}

		fun build(firstStep: Int, endStep: Int): FollowWalk {
			val n = cells.size - 1
			val waypoints = it.unimi.dsi.fastutil.ints.IntArrayList()
			waypoints.add(0)
			var anchor = 0
			while (anchor < n) {
				if (!plain(anchor + 1)) {
					forcedLeg(anchor, anchor + 1)
					anchor++
					waypoints.add(anchor)
					continue
				}
				var best = anchor + 1
				var misses = 0
				var k = anchor + 2
				while (k <= n && plain(k) && FollowWalk.distance(x(anchor), z(anchor), x(k), z(k)) <= MAX_LEG) {
					if (legClear(x(anchor), z(anchor), x(k), z(k), y(anchor), y(k), record = false)) {
						best = k
						misses = 0
					} else if (++misses >= PULL_MISSES) {
						break
					}
					k++
				}
				if (!legClear(x(anchor), z(anchor), x(best), z(best), y(anchor), y(best), record = true)) {
					// The single cell step the search verified (a corner cut by the search's own corner rule).
					forcedLeg(anchor, best)
				}
				anchor = best
				waypoints.add(anchor)
			}
			val m = waypoints.size
			val xs = DoubleArray(m) { x(waypoints.getInt(it)) }
			val zs = DoubleArray(m) { z(waypoints.getInt(it)) }
			val cellIndex = IntArray(m) { waypoints.getInt(it) - 1 }
			val cut = DoubleArray(m)
			val brake = BooleanArray(m)
			for (w in 1 until m - 1) cut[w] = cornerCut(waypoints.getInt(w - 1), waypoints.getInt(w), waypoints.getInt(w + 1), xs, zs, w)
			coast.addAll(corridor)
			classifyBeside()
			for (w in 1 until m) brake[w] = classifyOvershoot(xs, zs, w, y(waypoints.getInt(w)))
			return FollowWalk(firstStep, endStep, xs, zs, cellIndex, cut, brake, corridor, coast)
		}

		/** A leg the search verified cell by cell (a rise, a drop, water): its cells and a diagonal's corners. */
		private fun forcedLeg(from: Int, to: Int) {
			val fx = BlockPos.getX(cells[from])
			val fz = BlockPos.getZ(cells[from])
			val tx = BlockPos.getX(cells[to])
			val tz = BlockPos.getZ(cells[to])
			add(fx, fz, y(from))
			add(tx, tz, y(to))
			if (fx != tx && fz != tz) {
				add(tx, fz, max(y(from), y(to)))
				add(fx, tz, max(y(from), y(to)))
			}
			if (from == 0) {
				add(floor(startX).toInt(), floor(startZ).toInt(), y(0))
			}
		}

		private fun add(x: Int, z: Int, level: Int) {
			val column = WalkModel.column(x, z)
			corridor.add(column)
			if (!levelOf.containsKey(column)) levelOf.put(column, level)
		}

		/**
		 * Whether the body from ([ax], [az]) at level [ya] to ([bx], [bz]) at level [yb] (equal, or [yb] lower) walks on
		 * standable dry columns: every column under the body (its centre and its four corners) stands at the body's
		 * level or one block lower with head room, and at least one holds the body up; once none does, the body steps one
		 * block down (never below [yb]). It never rises. [record] adds the columns to the corridor when it passes.
		 */
		fun legClear(ax: Double, az: Double, bx: Double, bz: Double, ya: Int, yb: Int, record: Boolean): Boolean {
			if (yb > ya) return false
			pending.clear()
			pendingLevels.clear()
			val length = FollowWalk.distance(ax, az, bx, bz)
			val samples = max(1, Math.ceil(length / SAMPLE).toInt())
			var level = ya
			for (i in 0..samples) {
				val t = i.toDouble() / samples
				val x = ax + (bx - ax) * t
				val z = az + (bz - az) * t
				var support = underBody(x, z, level)
				if (support < 0) return false
				if (support == 0) {
					if (level <= yb) return false
					level--
					support = underBody(x, z, level)
					if (support <= 0) return false
				}
				if (record) {
					for (point in 0 until 5) {
						pending.add(WalkModel.column(pointX(x, point), pointZ(z, point)))
						pendingLevels.add(level)
					}
				}
			}
			if (level != yb) return false
			if (record) {
				for (i in 0 until pending.size) {
					val column = pending.getLong(i)
					corridor.add(column)
					if (!levelOf.containsKey(column)) levelOf.put(column, pendingLevels.getInt(i))
				}
			}
			return true
		}

		/**
		 * The columns under the body at ([x], [z]) on [level]: -1 when one of them can take no body there (a wall, a
		 * hole, water), else how many hold it up on that level (the rest are one block lower).
		 */
		private fun underBody(x: Double, z: Double, level: Int): Int {
			var support = 0
			for (point in 0 until 5) {
				val px = pointX(x, point)
				val pz = pointZ(z, point)
				if (walkable(px, level, pz)) support++ else if (!stepDown(px, level, pz)) return -1
			}
			return support
		}

		/** Point 0 is the body's centre, 1..4 its corners. */
		private fun pointX(x: Double, point: Int): Int =
			floor(if (point == 0) x else x + if (point and 1 == 0) -BODY_HALF else BODY_HALF).toInt()

		private fun pointZ(z: Double, point: Int): Int =
			floor(if (point == 0) z else z + if (point <= 2) -BODY_HALF else BODY_HALF).toInt()

		private fun walkable(x: Int, y: Int, z: Int): Boolean = terrain.standable(x, y, z) && terrain.dry(x, y, z)

		/** The body's edge over ground one block lower: standable and dry there, head room at the walk level. */
		private fun stepDown(x: Int, y: Int, z: Int): Boolean =
			walkable(x, y - 1, z) && terrain.flags(x, y + 1, z) and WarpBlocks.PASSABLE != 0

		/**
		 * The largest cut (multiple of [CUT_STEP], up to [MAX_CUT] and the legs' lengths) around waypoint [w] for which
		 * every chord between the two legs, [CHORD_SPACING] apart, stays on the waypoint's level.
		 */
		private fun cornerCut(before: Int, at: Int, after: Int, xs: DoubleArray, zs: DoubleArray, w: Int): Double {
			if (!plainLeg(before, at) || !plainLeg(at, after)) return 0.0
			val level = y(at)
			val lengthIn = FollowWalk.distance(xs[w - 1], zs[w - 1], xs[w], zs[w])
			val lengthOut = FollowWalk.distance(xs[w], zs[w], xs[w + 1], zs[w + 1])
			if (lengthIn < 1.0E-6 || lengthOut < 1.0E-6) return 0.0
			val inX = (xs[w] - xs[w - 1]) / lengthIn
			val inZ = (zs[w] - zs[w - 1]) / lengthIn
			val outX = (xs[w + 1] - xs[w]) / lengthOut
			val outZ = (zs[w + 1] - zs[w]) / lengthOut
			var d = floor(min(MAX_CUT, min(lengthIn, lengthOut)) / CUT_STEP) * CUT_STEP
			while (d >= CUT_STEP) {
				if (triangleClear(xs[w], zs[w], inX, inZ, outX, outZ, d, level, record = false)) {
					triangleClear(xs[w], zs[w], inX, inZ, outX, outZ, d, level, record = true)
					return d
				}
				d -= CUT_STEP
			}
			return 0.0
		}

		private fun triangleClear(wx: Double, wz: Double, inX: Double, inZ: Double, outX: Double, outZ: Double, d: Double, level: Int, record: Boolean): Boolean {
			var t = d
			while (t > 1.0E-6) {
				if (!legClear(wx - inX * t, wz - inZ * t, wx + outX * t, wz + outZ * t, level, level, record)) return false
				t -= CHORD_SPACING
			}
			return true
		}

		/** The cells between waypoint cells [from] and [to] (indices into the run) are all plain steps on one level. */
		private fun plainLeg(from: Int, to: Int): Boolean {
			for (i in from + 1..to) if (!plain(i) || y(i) != y(from)) return false
			return true
		}

		/** The columns right beside the corridor, at the level of the corridor column next to them. */
		private fun classifyBeside() {
			val columns = corridor.toLongArray()
			for (column in columns) {
				val x = BlockPos.getX(column)
				val z = BlockPos.getZ(column)
				val level = levelOf.get(column)
				for (dx in -1..1) for (dz in -1..1) {
					if (dx == 0 && dz == 0) continue
					val side = WalkModel.column(x + dx, z + dz)
					if (coast.contains(side)) continue
					if (classify(terrain, x + dx, level, z + dz) != Coast.HARMFUL) coast.add(side)
				}
			}
		}

		/**
		 * The columns within the coast distance of waypoint [w] on the far side of its incoming direction: holding and
		 * harmless ones join the coast; true when a harmful one lies in the overshoot (within a block of the straight
		 * line on past the waypoint).
		 */
		private fun classifyOvershoot(xs: DoubleArray, zs: DoubleArray, w: Int, level: Int): Boolean {
			val length = FollowWalk.distance(xs[w - 1], zs[w - 1], xs[w], zs[w])
			if (length < 1.0E-6) return false
			val dirX = (xs[w] - xs[w - 1]) / length
			val dirZ = (zs[w] - zs[w - 1]) / length
			var harmfulAhead = false
			val radius = Math.ceil(reach).toInt()
			val cx = floor(xs[w]).toInt()
			val cz = floor(zs[w]).toInt()
			for (dx in -radius..radius) for (dz in -radius..radius) {
				val x = cx + dx
				val z = cz + dz
				val ox = x + 0.5 - xs[w]
				val oz = z + 0.5 - zs[w]
				val along = ox * dirX + oz * dirZ
				if (along < -0.5 || ox * ox + oz * oz > reach * reach) continue
				val column = WalkModel.column(x, z)
				if (corridor.contains(column)) continue
				if (classify(terrain, x, level, z) == Coast.HARMFUL) {
					if (along >= 0.0 && abs(ox * dirZ - oz * dirX) <= 1.0) harmfulAhead = true
				} else {
					coast.add(column)
				}
			}
			return harmfulAhead
		}
	}

	/** How a coast that reaches column ([x], [z]) at feet level [y] ends; see [FollowWalks]. */
	fun classify(terrain: FollowTerrain, x: Int, y: Int, z: Int): Coast {
		if (terrain.coastHolds(x, y, z)) return Coast.HOLDS
		val feet = terrain.flags(x, y, z)
		val head = terrain.flags(x, y + 1, z)
		if ((feet or head) and (WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL) != 0) return Coast.HARMFUL
		for (depth in 1..HARMLESS_DROP + 1) {
			val flags = terrain.flags(x, y - depth, z)
			if (flags and (WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL) != 0) return Coast.HARMFUL
			if (flags and WarpBlocks.WATER != 0) return Coast.HARMLESS
			// Solid at depth: the feet land depth - 1 blocks lower.
			if (flags and WarpBlocks.PASSABLE == 0) return if (flags and WarpBlocks.SUPPORT != 0) Coast.HARMLESS else Coast.HARMFUL
		}
		return Coast.HARMFUL
	}
}
