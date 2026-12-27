package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.HashCommon
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import it.unimi.dsi.fastutil.longs.LongSet
import it.unimi.dsi.fastutil.longs.LongSets
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Bounded best-first search over standing cells ([WalkCells]) from [start], run in slices ([run] with a node budget) so
 * the client thread never spends more than a slice per tick. Costs are in blocks of a flat run: the step length (1 or √2),
 * what the ticks that a rise, a jump or a fall really takes ([stepCost], measured with [WalkMotion]) are worth at the
 * player's speed ([WalkPhysics.runSpeed]), and the target cell's [WalkCells.penalty] (walls, edges, harm) and what lava close
 * by costs ([LavaEdges]), so the cheapest way is quick and in the middle of the tunnel. A climb costs its ticks too ([WalkClimb]).
 *
 * With a [goal] (or several [goals]) it is A* (octile heuristic, admissible: every step costs at least its length);
 * without one ([NO_GOAL]) it is Dijkstra over everything within [maxBlocks] of way, which a module's choice of its spot
 * reads: every settled cell has its exact cheapest cost ([costOf]) and path ([pathTo]). [maxNodes] caps the settled cells
 * either way.
 *
 * An A* also counts ways through the world that is not loaded: a cell at its border leads on to the goal at [beyondPrice]
 * per block of straight distance. Once nothing known can be shorter than the best of these the search ends there
 * ([leadsOn]), and [partialPath] is the way to that border. When neither is found (no way at all, or the cap) it is the way
 * to the settled cell nearest to a goal, without a way at all not down where the feet could not come back up.
 * [bannedEdges] holds edges ([edgeKey]) that stalled the walker. Pure apart from reading [cells]; one instance per search,
 * single thread.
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
	goals: LongSet = if (goal == NO_GOAL) LongSets.EMPTY_SET else LongSets.singleton(goal),
	/** Ladders and vines as moves of the way, null for a way on the ground only. */
	private val climbs: WalkClimb? = null,
	/** Jumps over gaps and up onto ledges as well. */
	private val leaps: WalkLeap? = null,
	/** What it costs to end on a cell that is no goal instead ([TravelGoal.detour]), infinite where that will not do. */
	private val instead: ((cell: Long) -> Double)? = null,
	/** Chunks (`ChunkPos.pack`) that were loaded when the trip turned back from them: no border of the world but for want of another ([SEEN_COST]). */
	private val seen: LongSet = LongSets.EMPTY_SET,
	/** Ways through water as well, at its prices; null keeps to dry ground. */
	private val water: WaterWay? = null,
	/**
	 * What a climb or a leap costs against the same time on foot: more where warps go past most of a way round it. It only chooses
	 * between known ways: against the world that is not loaded and an end [instead] of a goal they count with their plain time.
	 */
	private val moveCost: Double = 1.0,
	/** The same for climbs alone, which warps shorten as well. */
	private val climbCost: Double = moveCost,
	/** What a block of straight distance costs through the world that is not loaded ([BEYOND_COST], [AROUND_COST]); infinite when only a known way will do. */
	private val beyondPrice: Double = BEYOND_COST,
) {
	/** What the search does later, when nothing cheaper is left: looks for leaps off [node] towards [edges] (bits; no [leap] yet), or takes that one. */
	private class Later(val node: Int, val leap: WalkLeap.Leap?, val price: Double, val edges: Int, val dearer: Double)

	enum class Status { RUNNING, FOUND, EXHAUSTED }

	private val index = Long2IntOpenHashMap().apply { defaultReturnValue(-1) }
	private var cellOf = LongArray(INITIAL)
	private var cost = DoubleArray(INITIAL)
	/** The part of each node's [cost] that is only there for [moveCost]. */
	private var dearer = DoubleArray(INITIAL)
	/** Blocks of way to each node, for [maxBlocks]. */
	private var way = DoubleArray(INITIAL)
	/** Blocks of water in a row up to each node, for [water]. */
	private var wet = DoubleArray(INITIAL)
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

	/** What a leap has to save at least: looking for one costs far more than taking a few steps more. */
	private var leapGain = 0.0

	private val scratch = LongArray(1)
	private val penalties = Long2IntOpenHashMap().apply { defaultReturnValue(-1) }
	private val lava = LavaEdges(cells)

	var status = Status.RUNNING
		private set

	/** Cells settled (popped with their final cost) so far. */
	var settled = 0
		private set

	/** Settled node on dry ground closest to a goal ([nearestGoal]; A* fallback when the cap is hit). */
	private var closestNode = -1
	private var closestDistance = Double.MAX_VALUE
	private var goalNode = -1

	/** Settled node at the border of the loaded world with the shortest way to the goal by what is known, and that way's cost. */
	private var borderNode = -1
	private var borderCost = Double.MAX_VALUE

	/** What the whole way costs by what is known when it [leadsOn]. */
	val promise: Double get() = borderCost

	/** Settled node that does best [instead] of a goal, and what its way costs with that. */
	private var insteadNode = -1
	private var insteadCost = Double.MAX_VALUE

	/** Where a way to the goals ends: over one on the ground under water ([over]). */
	private val ends: LongSet = if (water == null) goals else LongOpenHashSet(goals.size).also { goals.forEach { cell -> it.add(over(cell)) } }
	private val hasGoal = !ends.isEmpty()
	private val goalCells = ends.toLongArray()

	/** The box around [ends]: no goal is nearer than it, so the distance to it stays an admissible heuristic. */
	private var goalMinX = Int.MAX_VALUE
	private var goalMinZ = Int.MAX_VALUE
	private var goalMaxX = Int.MIN_VALUE
	private var goalMaxZ = Int.MIN_VALUE

	init {
		ends.forEach { cell ->
			goalMinX = min(goalMinX, BlockPos.getX(cell))
			goalMinZ = min(goalMinZ, BlockPos.getZ(cell))
			goalMaxX = max(goalMaxX, BlockPos.getX(cell))
			goalMaxZ = max(goalMaxZ, BlockPos.getZ(cell))
		}
		if (if (water == null) !WalkCells.standable(cells, start) else LiquidCells.kind(cells, start) == LiquidCells.NONE) {
			status = Status.EXHAUSTED
		} else {
			val node = add(start, -1, WalkCells.NONE, 0.0, 0.0)
			push(node, heuristic(start))
			leapsFrom = heuristic(start) * LEAP_DETOUR
			leapGain = heuristic(start) * LEAP_GAIN
		}
	}

	/** Runs up to [budget] node expansions; returns the status afterwards. */
	fun run(budget: Int): Status {
		var left = budget
		while (status == Status.RUNNING && left-- > 0) {
			if (heapSize == 0) {
				if (insteadCost <= borderCost) goalNode = insteadNode
				status = if (found) Status.FOUND else Status.EXHAUSTED
				break
			}
			val key = heapKey[0]
			val node = pop()
			if (node >= 0 && closed[node]) continue
			val most = min(borderCost, insteadCost)
			if (key >= most) {
				// What is only this dear for [moveCost] is still to be looked at: the rest of the heap is gone through for it.
				if (moveCost > 1.0 || climbCost > 1.0) {
					if (key - (if (node >= 0) dearer[node] else later[-1 - node].dearer) >= most) continue
				} else {
					if (insteadCost <= borderCost) goalNode = insteadNode
					status = if (found) Status.FOUND else Status.EXHAUSTED
					break
				}
			}
			if (node < 0) {
				left -= leapWork(later[-1 - node])
				continue
			}
			closed[node] = true
			settled++
			val cell = cellOf[node]
			if (hasGoal) {
				// The heuristic never exceeds the distance: only a cell it calls nearer can be nearer.
				val afloat = water != null && LiquidCells.wet(cells, cell)
				if (!afloat && heuristic(cell) < closestDistance) {
					val distance = nearestGoal(cell)
					if (distance < closestDistance) {
						closestDistance = distance
						closestNode = node
					}
				}
				if (ends.contains(cell)) {
					goalNode = node
					status = Status.FOUND
					break
				}
				if (instead != null) {
					val whole = cost[node] - dearer[node] + instead.invoke(cell) + if (afloat) WET_END else 0.0
					if (whole < insteadCost) {
						insteadCost = whole
						insteadNode = node
					}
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
		val feet = if (water == null) WalkCells.feetY(cells, cell) else LiquidCells.feetY(cells, cell)
		val inWater = water != null && LiquidCells.wet(cells, cell)
		var edges = 0
		for (direction in 0 until 8) {
			var moveKind = if (water == null) WalkCells.move(cells, x, y, z, direction, scratch, physics) else LiquidCells.move(cells, x, y, z, direction, scratch, physics)
			if (moveKind == WalkCells.NONE && direction >= 4) moveKind = WalkCells.corner(cells, x, y, z, direction, scratch, physics)
			if (moveKind == WalkCells.NONE || BlockPos.getY(scratch[0]) < y - 1) edges = edges or (1 shl direction)
			if (moveKind == WalkCells.NONE) {
				if (hasGoal) lookBeyond(node, x, y, z, direction)
				continue
			}
			val target = scratch[0]
			if (bannedEdges != null && bannedEdges.contains(edgeKey(cell, target))) continue
			val length = if (direction >= 4) SQRT2 else 1.0
			val corner = when {
				direction >= 4 && (moveKind == WalkCells.CORNER || moveKind == WalkCells.JUMP) -> CORNER_COST
				moveKind == WalkCells.CORNER -> GAP_COST
				else -> 0.0
			}
			offer(node, inWater, target, moveKind, length, stepCost(length, moveKind, feet, target) + corner, 1.0)
		}
		// Out of the water neither a climb nor a leap begins.
		if (inWater) return
		climbs?.from(x, y, z) { climb, price ->
			if (bannedEdges?.contains(edgeKey(cell, climb.to)) != true) offer(node, false, climb.to, WalkClimb.CLIMB, price, price, climbCost)
		}
		if (leaps == null || edges == 0) return
		val least = leaps.leastPrice + leapGain
		val soonest = cost[node] + heuristic(cell)
		val key = max(soonest + least * moveCost, leapsFrom)
		defer(Later(node, null, 0.0, edges, key - max(soonest - dearer[node] + least, leapsFrom)), key)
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
				leaps.over(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell), direction, ::isClosed) { found, price ->
					// The run-up begins behind the edge: only where the way leads already.
					val start = index.get(found.from)
					if (start >= 0 && closed[start] && improves(start, found, price) && bannedEdges?.contains(edgeKey(found.from, found.to)) != true) {
						defer(
							Later(start, found, price, 0, dearer[start] + price * (moveCost - 1.0)),
							cost[start] + price * moveCost + penalty(found.to, false) + heuristic(found.to),
						)
					}
				}
			}
			return LEAP_SCAN_WORK
		}
		if (!improves(what.node, leap, what.price)) return 0
		if (leaps.flies(leap)) offer(what.node, false, leap.to, WalkLeap.LEAP, straight(cell, leap.to), what.price, moveCost)
		return LEAP_FLIGHT_WORK
	}

	private fun isClosed(cell: Long): Boolean = index.get(cell).let { it >= 0 && closed[it] }

	private fun improves(node: Int, leap: WalkLeap.Leap, price: Double): Boolean {
		val existing = index.get(leap.to)
		return existing < 0 || !closed[existing] && cost[existing] > cost[node] + price * moveCost + penalty(leap.to, false)
	}

	/** From [node], [inWater] or not, to [target], [length] blocks of way for [price], [times] over; what water there costs and the target's own [penalty] come on top. */
	private fun offer(node: Int, inWater: Boolean, target: Long, moveKind: Int, length: Double, price: Double, times: Double) {
		val targetKind = if (water == null || !inWater && moveKind == WalkCells.WALK) LiquidCells.DRY else LiquidCells.kind(cells, target)
		val swims = targetKind == LiquidCells.WADE || targetKind == LiquidCells.FLOAT
		val penalty = penalty(target, swims)
		val blocks = way[node] + length + penalty
		if (blocks > maxBlocks) return
		var step = price * times
		if (water != null && (inWater || swims)) {
			step = max(length, step + water.ticks(cells, inWater, wet[node], target, targetKind, length, 1.0 / physics.runSpeed) * physics.runSpeed)
		}
		val total = cost[node] + step + penalty
		val dear = dearer[node] + price * (times - 1.0)
		val existing = index.get(target)
		if (existing >= 0) {
			if (closed[existing] || cost[existing] <= total) return
			cost[existing] = total
			dearer[existing] = dear
			way[existing] = blocks
			parent[existing] = node
			kind[existing] = moveKind.toByte()
			wet[existing] = if (swims) wet[node] + length else 0.0
			push(existing, total + heuristic(target))
		} else {
			val added = add(target, node, moveKind, total, blocks)
			dearer[added] = dear
			wet[added] = if (swims) wet[node] + length else 0.0
			push(added, total + heuristic(target))
		}
	}

	/** The step from [node] in [direction] is none: if the chunk there is not loaded, the way may go on in it. */
	private fun lookBeyond(node: Int, x: Int, y: Int, z: Int, direction: Int) {
		val nx = x + WalkCells.DIRECTIONS_X[direction]
		val nz = z + WalkCells.DIRECTIONS_Z[direction]
		if (nx shr 4 == x shr 4 && nz shr 4 == z shr 4) return
		// Well above the feet too: a player in the way reads as unknown as well.
		if (cells.flags(nx, y, nz) and WarpBlocks.UNKNOWN == 0 || cells.flags(nx, y + BEYOND_CHECK, nz) and WarpBlocks.UNKNOWN == 0) return
		val whole = cost[node] - dearer[node] + beyondCost(cellOf[node], ChunkPos.pack(nx shr 4, nz shr 4))
		if (whole >= borderCost) return
		borderCost = whole
		borderNode = node
	}

	/** What the way from [cell] on to a goal costs through [chunk], which is not loaded. */
	private fun beyondCost(cell: Long, chunk: Long): Double = nearestGoal(cell) * beyondPrice + if (seen.contains(chunk)) SEEN_COST else 0.0

	/**
	 * A move over [length] blocks from [feet] height onto standing cell [target]: the body stops for a tick at every rise (two
	 * of them on a stair), breaks its stride for a jump, and down it waits for the fall ([WalkPhysics.dropTicks] off an edge).
	 * Never less than the length, which keeps the [heuristic] admissible.
	 */
	private fun stepCost(length: Double, moveKind: Int, feet: Double, target: Long): Double {
		// In the water nothing is stepped up or fallen down; into it a fall takes its time.
		if (moveKind == LiquidCells.SWIM) return length
		val rise = WalkCells.feetY(cells, target) - feet
		return when {
			moveKind == WalkCells.JUMP -> length + JUMP_TICKS * physics.runSpeed
			moveKind == WalkCells.DROP -> length + physics.dropTicks(-rise) * physics.runSpeed
			rise > LEVEL -> max(length, (if (WalkCells.stair(cells, target)) STAIR_TICKS else STEP_TICKS) * physics.runSpeed)
			rise < -LEVEL -> length - rise * WalkPhysics.STEP_DOWN_TICKS * physics.runSpeed
			else -> length
		}
	}

	private fun penalty(cell: Long, swims: Boolean): Double {
		val cached = penalties.get(cell)
		if (cached >= 0) return cached / PENALTY_SCALE
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val beside = if (swims) 0 else lava.ring(x, y, z)
		val value = WalkCells.penalty(cells, x, y, z, swims) + LAVA_PENALTY[beside] + (floorCost?.invoke(x, y, z) ?: 0.0)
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

	/**
	 * How far the nearest goal cell is, the height included: an estimate, unlike the [heuristic], which must never be too long
	 * (and with several goals is 0 everywhere in the box around them).
	 */
	private fun nearestGoal(cell: Long): Double {
		var nearest = Double.MAX_VALUE
		for (goal in goalCells) {
			val dx = abs(BlockPos.getX(goal) - BlockPos.getX(cell)).toDouble()
			val dy = abs(BlockPos.getY(goal) - BlockPos.getY(cell)).toDouble()
			val dz = abs(BlockPos.getZ(goal) - BlockPos.getZ(cell)).toDouble()
			nearest = min(nearest, octile(dx, dz) + dy * HEIGHT_COST)
		}
		return nearest
	}

	/** Octile distance only: at a low speed stairs take no longer than level ground, so the height difference has no admissible price. */
	private fun octile(dx: Double, dz: Double): Double = max(dx, dz) + (SQRT2 - 1.0) * min(dx, dz)

	/** The search found a goal (A*). */
	val found: Boolean get() = goalNode >= 0

	/** The cell a way leads to so that a body gets to [cell]: the surface over ground under water ([LiquidCells.surface]), else itself. */
	fun over(cell: Long): Long = if (water == null) cell else LiquidCells.surface(cells, cell) ?: cell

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

	/** No goal found, but [partialPath] ends at the border of the loaded world, where the way may go on. */
	val leadsOn: Boolean get() = goalNode < 0 && borderNode >= 0 && borderCost <= closestCost

	/** The search came to [maxNodes] before a goal, or a border nearer by what is known. */
	val isCut: Boolean get() = goalNode < 0 && settled >= maxNodes && !leadsOn

	/**
	 * For a search that [isCut]: [partialPath] ends on the cell not settled yet over which the way to a goal looks shortest. From there
	 * the next one goes on, while the settled cell nearest to a goal is a dead end: everything around it is settled.
	 */
	fun endOpen() {
		borderCost = Double.MAX_VALUE
		for (entry in 0 until heapSize) {
			val node = heapNode[entry]
			if (node < 0 || closed[node]) continue
			val whole = cost[node] - dearer[node] + nearestGoal(cellOf[node]) * AROUND_COST
			if (whole >= borderCost) continue
			borderCost = whole
			borderNode = node
		}
		if (borderNode >= 0) closestNode = -1
	}

	/** Every cell the feet get to is known, no goal is among them and no way leads out. */
	val nowhere: Boolean get() = status == Status.EXHAUSTED && settled < maxNodes && !leadsOn && goalNode < 0

	/** What the way over the settled cell nearest to a goal would cost if it went straight on from there. */
	private val closestCost: Double
		get() = if (closestNode < 0 || status == Status.EXHAUSTED && settled < maxNodes) Double.MAX_VALUE else cost[closestNode] - dearer[closestNode] + closestDistance * beyondPrice

	/** The path to the goal, else as near to it as the search came (see the class doc); null before anything settled. */
	fun partialPath(): WalkPath.Raw? {
		val node = if (goalNode >= 0) goalNode else if (leadsOn) borderNode else closestNode
		if (node < 0) return null
		return backtrack(if (nowhere) aboveDrops(node) else node)
	}

	/**
	 * [node], or where its way comes to the first [WalkCells.DROP] that the feet could not step back up: nothing leads to a goal
	 * from down there either.
	 */
	private fun aboveDrops(node: Int): Int {
		var end = node
		var at = node
		while (parent[at] >= 0) {
			val from = parent[at]
			if (WalkPath.oneWay(kind[at].toInt(), cellOf[from], cellOf[at])) end = from
			at = from
		}
		return end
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
		dearer = dearer.copyOf(size)
		way = way.copyOf(size)
		wet = wet.copyOf(size)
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

		/** Ticks a jump takes longer than running on. */
		private const val JUMP_TICKS = 8.0
		/** Ticks up a full block or slab, and up a stair, at least. */
		private const val STEP_TICKS = 1.0
		private const val STAIR_TICKS = 2.0
		/** What a step over a corner costs more than a diagonal one (blocks): the feet have to hit it, a short way around is as quick. */
		private const val CORNER_COST = 1.5
		/** And a step over a gap in the floor: into it the body falls. */
		private const val GAP_COST = 3.0
		/**
		 * Extra cost of a cell with no lava to fall into, with some one column away and two ([LavaEdges.ring]): enough to walk along
		 * the other side of a path. With much more of it (6.0 at Speed 400 lost trips) a known way over a lake's rim looks longer than any
		 * through the world that is not loaded.
		 */
		private val LAVA_PENALTY = doubleArrayOf(0.0, 1.0, 0.4)
		/** Floors this close (carpets, a snow layer) are level. */
		private const val LEVEL = 0.2

		/** What looking for the leaps of a cell, and flying one, takes in expanded cells. */
		private const val LEAP_SCAN_WORK = 4
		private const val LEAP_FLIGHT_WORK = 20
		/** Ways up to this many times the straight line are walked without a leap: they are planned at once, and people run on rather than hop. */
		private const val LEAP_DETOUR = 1.5
		/** A leap saves at least this part of the straight line. */
		private const val LEAP_GAIN = 0.15

		/** Cost of a block of straight distance through the world that is not loaded: a real way there winds. */
		const val BEYOND_COST = 1.3
		/** The same towards a goal whose own surroundings are loaded: what lies between is known, and the way through the rest leads round it. */
		const val AROUND_COST = 2.4
		/** Blocks of way for each block up or down: stairs and slopes seldom lead towards the goal themselves (2.0 lost trips). */
		private const val HEIGHT_COST = 2.5
		private const val BEYOND_CHECK = 8
		/** Way (blocks) worth going to end on dry ground beside the goal and not in the water there. */
		private const val WET_END = 30.0
		/** Way (blocks) worth going instead of back to where the trip turned round. */
		private const val SEEN_COST = 1000.0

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
