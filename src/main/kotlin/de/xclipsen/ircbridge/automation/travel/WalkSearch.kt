package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.HashCommon
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.LongSet
import it.unimi.dsi.fastutil.longs.LongSets
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Bounded best-first search over standing cells ([WalkCells]) from [start], run in slices ([run] with a node budget) so
 * the client thread never spends more than a slice per tick. Costs are in blocks of a flat run: the step length (1 or √2),
 * what the ticks that a rise, a jump or a fall really takes ([stepCost], measured with [WalkMotion]) are worth at the
 * player's speed ([WalkPhysics.runSpeed]), and the target cell's [WalkCells.penalty] (walls, edges, harm), so the cheapest
 * way is quick and in the middle of the tunnel. A climb costs its ticks too ([WalkClimb]).
 *
 * With a [goal] (or several [goals]) it is A* (octile heuristic, admissible: every step costs at least its length);
 * without one ([NO_GOAL]) it is Dijkstra over everything within [maxBlocks] of way, which a module's choice of its spot reads: every
 * settled cell has its exact cheapest cost ([costOf]) and path ([pathTo]). [maxNodes] caps the settled cells either way; an A*
 * that hits the cap returns the path to the settled cell nearest the goal ([partialPath]). [bannedEdges] holds edges
 * ([edgeKey]) that stalled the walker. Pure apart from reading [cells]; one instance per search, single thread.
 */
internal class WalkSearch(
	private val cells: WarpCells,
	val start: Long,
	goal: Long = NO_GOAL,
	private val maxNodes: Int = DEFAULT_MAX_NODES,
	/** Longest way in blocks, [penalty] included but not what rises, jumps and falls cost: as far at every speed. */
	private val maxBlocks: Double = Double.MAX_VALUE,
	private val bannedEdges: LongOpenHashSet? = null,
	/** Extra cost of standing in a cell beyond [WalkCells.penalty] (the walker's: slippery floors), cached per cell. */
	private val floorCost: ((x: Int, y: Int, z: Int) -> Double)? = null,
	/** The player's step, jump and fall attributes the moves are planned with ([WalkCells.move]). */
	val physics: WalkPhysics = WalkPhysics.VANILLA,
	/** Several goal cells instead of one [goal]: the way ends at the one that is cheapest to reach. */
	private val goals: LongSet = if (goal == NO_GOAL) LongSets.EMPTY_SET else LongSets.singleton(goal),
	/** Ladders and vines as moves of the way, null for a way on the ground only. */
	private val climbs: WalkClimb? = null,
	/** Jumps over gaps and up onto ledges as well. */
	private val leaps: WalkLeap? = null,
) {
	/** What the search does later, when nothing cheaper is left: looks for leaps off [node] towards [edges] (bits; no [leap] yet), or takes that one. */
	private class Later(val node: Int, val leap: WalkLeap.Leap?, val price: Double, val edges: Int = 0)

	enum class Status { RUNNING, FOUND, EXHAUSTED }

	private val index = Long2IntOpenHashMap().apply { defaultReturnValue(-1) }
	private var cellOf = LongArray(INITIAL)
	private var cost = DoubleArray(INITIAL)
	/** Blocks of way to each node, for [maxBlocks]. */
	private var way = DoubleArray(INITIAL)
	private var parent = IntArray(INITIAL)
	private var kind = ByteArray(INITIAL)
	private var closed = BooleanArray(INITIAL)
	private var nodes = 0

	private var heapNode = IntArray(INITIAL)
	private var heapKey = DoubleArray(INITIAL)
	private var heapSize = 0

	/** Entry -1 - index of the heap. */
	private val later = ArrayList<Later>()

	/** A way this dear, or none, is worth looking for leaps: on foot it goes a long way round. */
	private var leapsFrom = 0.0

	private val scratch = LongArray(1)
	private val penalties = Long2IntOpenHashMap().apply { defaultReturnValue(-1) }

	var status = Status.RUNNING
		private set

	/** Cells settled (popped with their final cost) so far. */
	var settled = 0
		private set

	/** Settled node closest to a goal ([nearestGoal]; A* fallback when the cap is hit). */
	private var closestNode = -1
	private var closestDistance = Double.MAX_VALUE
	private var goalNode = -1

	private val hasGoal = !goals.isEmpty()
	private val goalCells = goals.toLongArray()

	/** The box around [goals]: no goal is nearer than it, so the distance to it stays an admissible heuristic. */
	private var goalMinX = Int.MAX_VALUE
	private var goalMinZ = Int.MAX_VALUE
	private var goalMaxX = Int.MIN_VALUE
	private var goalMaxZ = Int.MIN_VALUE

	init {
		goals.forEach { cell ->
			goalMinX = min(goalMinX, BlockPos.getX(cell))
			goalMinZ = min(goalMinZ, BlockPos.getZ(cell))
			goalMaxX = max(goalMaxX, BlockPos.getX(cell))
			goalMaxZ = max(goalMaxZ, BlockPos.getZ(cell))
		}
		if (!WalkCells.standable(cells, start)) {
			status = Status.EXHAUSTED
		} else {
			val node = add(start, -1, WalkCells.NONE, 0.0, 0.0)
			push(node, heuristic(start))
			leapsFrom = heuristic(start) * LEAP_DETOUR
		}
	}

	/** Runs up to [budget] node expansions; returns the status afterwards. */
	fun run(budget: Int): Status {
		var left = budget
		while (status == Status.RUNNING && left-- > 0) {
			if (heapSize == 0) {
				status = Status.EXHAUSTED
				break
			}
			val node = pop()
			if (node < 0) {
				left -= leapWork(later[-1 - node])
				continue
			}
			if (closed[node]) continue
			closed[node] = true
			settled++
			val cell = cellOf[node]
			if (hasGoal) {
				// The heuristic never exceeds the distance: only a cell it calls nearer can be nearer.
				if (heuristic(cell) < closestDistance) {
					val distance = nearestGoal(cell)
					if (distance < closestDistance) {
						closestDistance = distance
						closestNode = node
					}
				}
				if (goals.contains(cell)) {
					goalNode = node
					status = Status.FOUND
					break
				}
			}
			if (settled >= maxNodes) {
				status = Status.EXHAUSTED
				break
			}
			expand(node, cell)
		}
		return status
	}

	/** Runs to the end (tests, the unbounded reference search). */
	fun runAll(): Status {
		while (run(4096) == Status.RUNNING) Unit
		return status
	}

	private fun expand(node: Int, cell: Long) {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val feet = WalkCells.feetY(cells, cell)
		var edges = 0
		for (direction in 0 until 8) {
			val moveKind = WalkCells.move(cells, x, y, z, direction, scratch, physics)
			if (moveKind == WalkCells.NONE || BlockPos.getY(scratch[0]) < y) edges = edges or (1 shl direction)
			if (moveKind == WalkCells.NONE) continue
			val target = scratch[0]
			if (bannedEdges != null && bannedEdges.contains(edgeKey(cell, target))) continue
			val length = if (direction >= 4) SQRT2 else 1.0
			offer(node, target, moveKind, length, stepCost(length, moveKind, feet, target))
		}
		climbs?.from(x, y, z) { climb, price ->
			if (bannedEdges?.contains(edgeKey(cell, climb.to)) != true) offer(node, climb.to, WalkClimb.CLIMB, price, price)
		}
		if (leaps != null && edges != 0) defer(Later(node, null, 0.0, edges), max(cost[node] + heuristic(cell) + leaps.leastPrice, leapsFrom))
	}

	private fun defer(what: Later, key: Double) {
		later += what
		push(-later.size, key)
	}

	/**
	 * Most places a leap leads to are reached cheaper on foot. So its cell is only searched for leaps when nothing cheaper than one
	 * is left, and one only flown when it would be taken next. Returns what that is worth in cells.
	 */
	private fun leapWork(what: Later): Int {
		val leaps = leaps ?: return 0
		val cell = cellOf[what.node]
		val leap = what.leap
		if (leap == null) {
			for (direction in 0 until 8) {
				if (what.edges and (1 shl direction) == 0) continue
				leaps.over(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell), direction) { found, price ->
					// The run-up begins behind the edge: only where the way leads already.
					val start = index.get(found.from)
					if (start >= 0 && closed[start] && improves(start, found, price) && bannedEdges?.contains(edgeKey(found.from, found.to)) != true) {
						defer(Later(start, found, price), cost[start] + price + penalty(found.to) + heuristic(found.to))
					}
				}
			}
			return LEAP_SCAN_WORK
		}
		if (!improves(what.node, leap, what.price)) return 0
		if (leaps.flies(leap)) offer(what.node, leap.to, WalkLeap.LEAP, straight(cell, leap.to), what.price)
		return LEAP_FLIGHT_WORK
	}

	private fun improves(node: Int, leap: WalkLeap.Leap, price: Double): Boolean {
		val existing = index.get(leap.to)
		return existing < 0 || !closed[existing] && cost[existing] > cost[node] + price + penalty(leap.to)
	}

	/** From [node] to [target], [length] blocks of way for [price], the target's own [penalty] not yet counted. */
	private fun offer(node: Int, target: Long, moveKind: Int, length: Double, price: Double) {
		val penalty = penalty(target)
		val blocks = way[node] + length + penalty
		if (blocks > maxBlocks) return
		val total = cost[node] + price + penalty
		val existing = index.get(target)
		if (existing >= 0) {
			if (closed[existing] || cost[existing] <= total) return
			cost[existing] = total
			way[existing] = blocks
			parent[existing] = node
			kind[existing] = moveKind.toByte()
			push(existing, total + heuristic(target))
		} else {
			val added = add(target, node, moveKind, total, blocks)
			push(added, total + heuristic(target))
		}
	}

	/**
	 * A move over [length] blocks from [feet] height onto standing cell [target]: the body stops for a tick at every rise (two
	 * of them on a stair), breaks its stride for a jump, and down it waits for the fall. Never less than the length, which
	 * keeps the [heuristic] admissible.
	 */
	private fun stepCost(length: Double, moveKind: Int, feet: Double, target: Long): Double {
		val rise = WalkCells.feetY(cells, target) - feet
		return when {
			moveKind == WalkCells.JUMP -> length + JUMP_TICKS * physics.runSpeed
			rise > LEVEL -> max(length, (if (WalkCells.stair(cells, target)) STAIR_TICKS else STEP_TICKS) * physics.runSpeed)
			rise < -LEVEL -> length - rise * FALL_TICKS * physics.runSpeed
			else -> length
		}
	}

	private fun penalty(cell: Long): Double {
		val cached = penalties.get(cell)
		if (cached >= 0) return cached / PENALTY_SCALE
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val value = WalkCells.penalty(cells, x, y, z) + (floorCost?.invoke(x, y, z) ?: 0.0)
		penalties.put(cell, (value * PENALTY_SCALE).toInt())
		return value
	}

	private fun heuristic(cell: Long): Double {
		if (!hasGoal) return 0.0
		val x = BlockPos.getX(cell)
		val z = BlockPos.getZ(cell)
		val dx = max(0, max(goalMinX - x, x - goalMaxX)).toDouble()
		val dz = max(0, max(goalMinZ - z, z - goalMaxZ)).toDouble()
		return octile(dx, dz)
	}

	/** Distance to the nearest goal cell. With several of them the [heuristic] is 0 everywhere in the box around them. */
	private fun nearestGoal(cell: Long): Double {
		var nearest = Double.MAX_VALUE
		for (goal in goalCells) {
			val dx = abs(BlockPos.getX(goal) - BlockPos.getX(cell)).toDouble()
			val dz = abs(BlockPos.getZ(goal) - BlockPos.getZ(cell)).toDouble()
			nearest = min(nearest, octile(dx, dz))
		}
		return nearest
	}

	/** Octile distance only: at a low speed stairs take no longer than level ground, so the height difference has no admissible price. */
	private fun octile(dx: Double, dz: Double): Double = max(dx, dz) + (SQRT2 - 1.0) * min(dx, dz)

	/** The search found a goal (A*). */
	val found: Boolean get() = goalNode >= 0

	/** Cheapest cost found to [cell] once settled, else NaN. */
	fun costOf(cell: Long): Double {
		val node = index.get(cell)
		return if (node >= 0 && closed[node]) cost[node] else Double.NaN
	}

	/** Every settled cell with its cost (in the order the search first reached them, not by cost). */
	inline fun forEachSettled(action: (cell: Long, cost: Double) -> Unit) {
		for (node in 0 until nodeCount) if (isClosed(node)) action(cellAt(node), costAt(node))
	}

	val nodeCount: Int get() = nodes

	fun isClosed(node: Int): Boolean = closed[node]

	fun cellAt(node: Int): Long = cellOf[node]

	fun costAt(node: Int): Double = cost[node]

	/** The path from [start] to settled [cell] (both included) with the kind of the move into each cell, or null. */
	fun pathTo(cell: Long): WalkPath.Raw? {
		val node = index.get(cell)
		if (node < 0 || !closed[node]) return null
		return backtrack(node)
	}

	/** The path to the goal, or (cap hit) to the settled cell nearest it; null before anything settled. */
	fun partialPath(): WalkPath.Raw? {
		val node = if (goalNode >= 0) goalNode else closestNode
		return if (node < 0) null else backtrack(node)
	}

	private fun backtrack(end: Int): WalkPath.Raw {
		var length = 0
		var node = end
		while (node >= 0) {
			length++
			node = parent[node]
		}
		val path = LongArray(length)
		val kinds = ByteArray(length)
		node = end
		var at = length - 1
		while (node >= 0) {
			path[at] = cellOf[node]
			kinds[at] = kind[node]
			at--
			node = parent[node]
		}
		return WalkPath.Raw(path, kinds, cost[end], physics.stepHeight)
	}

	private fun add(cell: Long, from: Int, moveKind: Int, total: Double, blocks: Double): Int {
		if (nodes == cellOf.size) grow()
		val node = nodes++
		cellOf[node] = cell
		cost[node] = total
		way[node] = blocks
		parent[node] = from
		kind[node] = moveKind.toByte()
		closed[node] = false
		index.put(cell, node)
		return node
	}

	private fun grow() {
		val size = cellOf.size * 2
		cellOf = cellOf.copyOf(size)
		cost = cost.copyOf(size)
		way = way.copyOf(size)
		parent = parent.copyOf(size)
		kind = kind.copyOf(size)
		closed = closed.copyOf(size)
	}

	private fun push(node: Int, key: Double) {
		if (heapSize == heapNode.size) {
			heapNode = heapNode.copyOf(heapSize * 2)
			heapKey = heapKey.copyOf(heapSize * 2)
		}
		var at = heapSize++
		while (at > 0) {
			val up = (at - 1) shr 1
			if (heapKey[up] <= key) break
			heapNode[at] = heapNode[up]
			heapKey[at] = heapKey[up]
			at = up
		}
		heapNode[at] = node
		heapKey[at] = key
	}

	private fun pop(): Int {
		val top = heapNode[0]
		val lastNode = heapNode[--heapSize]
		val lastKey = heapKey[heapSize]
		var at = 0
		while (true) {
			var child = at * 2 + 1
			if (child >= heapSize) break
			if (child + 1 < heapSize && heapKey[child + 1] < heapKey[child]) child++
			if (heapKey[child] >= lastKey) break
			heapNode[at] = heapNode[child]
			heapKey[at] = heapKey[child]
			at = child
		}
		heapNode[at] = lastNode
		heapKey[at] = lastKey
		return top
	}

	companion object {
		const val NO_GOAL = Long.MIN_VALUE
		const val DEFAULT_MAX_NODES = 20_000

		/** Ticks a jump takes longer than running on, and a fall per block of it. */
		private const val JUMP_TICKS = 8.0
		private const val FALL_TICKS = 1.5
		/** Ticks up a full block or slab, and up a stair, at least. */
		private const val STEP_TICKS = 1.0
		private const val STAIR_TICKS = 2.0
		/** Floors this close (carpets, a snow layer) are level. */
		private const val LEVEL = 0.2

		/** What looking for the leaps of a cell, and flying one, takes in expanded cells. */
		private const val LEAP_SCAN_WORK = 4
		private const val LEAP_FLIGHT_WORK = 20
		/** Ways up to this many times the straight line are walked without a leap: they are planned at once, and people run on rather than hop. */
		private const val LEAP_DETOUR = 1.3

		private const val SQRT2 = 1.4142135623730951
		private const val INITIAL = 1024
		private const val PENALTY_SCALE = 1000.0

		/** Key of the move [from] -> [to], for banned edges. */
		fun edgeKey(from: Long, to: Long): Long = HashCommon.mix(from) * 31L + HashCommon.mix(to)

		/** Horizontal straight-line distance between two cells' centres. */
		fun straight(from: Long, to: Long): Double {
			val dx = (BlockPos.getX(to) - BlockPos.getX(from)).toDouble()
			val dz = (BlockPos.getZ(to) - BlockPos.getZ(from)).toDouble()
			return sqrt(dx * dx + dz * dz)
		}
	}
}
