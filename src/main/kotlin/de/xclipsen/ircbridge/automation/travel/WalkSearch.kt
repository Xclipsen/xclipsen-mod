package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.HashCommon
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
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
 * player's speed ([WalkPhysics.runSpeed]), and the target cell's [WalkCells.extra] (walls, edges, harm, slow floors), so the cheapest way is
 * quick and in the middle of the tunnel. A climb costs its ticks too ([WalkClimb]).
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
	val cells: WarpCells,
	val start: Long,
	goal: Long = NO_GOAL,
	private val maxNodes: Int = DEFAULT_MAX_NODES,
	/** Longest way in blocks, [penalty] included but not what rises, jumps and falls cost: as far at every speed. */
	private val maxBlocks: Double = Double.MAX_VALUE,
	private val bannedEdges: LongOpenHashSet? = null,
	/** Extra cost of standing in a cell beyond [WalkCells.extra] (the walker's: slippery floors), cached per cell. */
	private val floorCost: ((x: Int, y: Int, z: Int) -> Double)? = null,
	/** The player's step, jump and fall attributes the moves are planned with ([WalkCells.move]). */
	val physics: WalkPhysics = WalkPhysics.VANILLA,
	/** Several goal cells instead of one [goal]: the way ends at the one that is cheapest to reach. */
	goals: LongSet = if (goal == NO_GOAL) LongSets.EMPTY_SET else LongSets.singleton(goal),
	/** Ladders and vines as moves of the way, null for a way on the ground only. */
	private val climbs: WalkClimb? = null,
	/** Jumps over gaps and up onto ledges as well. */
	private val leaps: WalkLeap? = null,
	/** And one warp onto a ledge or over a gap, where the way round is long. */
	private val warps: WalkWarp? = null,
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
	/** The floors of the world of [cells], for a search that is not over soon ([guideFrom]): it goes on by a [GoalGuide] made of them. */
	private val stands: StandSource? = null,
	/** Within so many blocks of a goal lie all cells that do [instead]. */
	private val insteadWithin: Int = 0,
	private val guideFrom: Int = GUIDE_FROM,
	/** What a block of straight distance costs through the world that is not loaded ([BEYOND_COST], [AROUND_COST]); infinite when only a known way will do. */
	private val beyondPrice: Double = BEYOND_COST,
	/** Extra cost of a climb or a deeper fall through the column (x, z) between two heights, beside that of the cell it ends on ([PadGuard.Past.passing]). */
	private val passing: ((x: Int, z: Int, low: Int, high: Int) -> Double)? = null,
	/** The feet stand until it is over: a hard search soon settles for a way that is nearly the best ([HURRY]). Else that has time. */
	isUrgent: Boolean = true,
	/** A way that costs as much will not do, and none such is looked for in a hurry. */
	private val limit: Double = Double.MAX_VALUE,
	/** The body warps, only not right now: this search does not know all it can do, and takes no goal for shut off ([pocket]). */
	private val lacksWarps: Boolean = false,
) {
	/** What the search does later, when nothing cheaper is left: looks for leaps off [node] towards [edges] (bits; no [leap] yet), or for [warps], or takes that leap. */
	private class Later(var node: Int, val leap: WalkLeap.Leap?, val price: Double, val edges: Int, var dearer: Double, val warps: Boolean = false)

	private class Hurry(val work: Int, val weight: Double)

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
	/** What is on no way to a goal by the [guide]. */
	private val aside = IntArrayList()

	/** Entry -1 - index of the heap. */
	private val later = ArrayList<Later>()

	/** Leaps found before the cell their run-up begins on was settled, by that cell. */
	private val runUps = Long2ObjectOpenHashMap<ArrayList<Later>>()

	/** A way this dear, or none, is worth looking for leaps: on foot it goes a long way round. */
	private var leapsFrom = 0.0

	/** What a leap has to save at least: looking for one costs far more than taking a few steps more. */
	private var leapGain = 0.0

	private val scratch = LongArray(1)
	private val penalties = Long2IntOpenHashMap().apply { defaultReturnValue(-1) }

	var status = Status.RUNNING
		private set

	/** What the rest of the way costs at least, once that is known better than by the straight line. */
	private var guide: GoalGuide? = null
	/** After so many cells it ends: no way leads to a goal from here on ([isHopeless]), and the place nearest to one is among the first. */
	private var endsAt = maxNodes
	private var asksAt = if (stands == null) Int.MAX_VALUE else if (stands.isMade) 0 else guideFrom

	/** Cells settled (popped with their final cost) so far. */
	var settled = 0
		private set

	/** What the way to the last of them costs: without a goal every cell that is nearer is settled. */
	var reached = 0.0
		private set

	/** What the search took so far, in cells settled: where a body jumps high, looking for leaps and flying them takes far more than all the rest. */
	var work = 0
		private set

	/** So many times over counts what the rest of a way costs by the [guide], and how often that went up already ([HURRY]). */
	private var weight = 1.0
	private var hurries = 0
	/** A body that warps, or will again: a little longer way has other warps on it, which mostly costs more than a shorter search saves. It is never in a hurry. */
	private val warping = moveCost > 1.0 || warps != null || lacksWarps
	private val patience = if (warping || limit < Double.MAX_VALUE) Double.POSITIVE_INFINITY else (HURRIED_SPEED / physics.runSpeed).coerceIn(1.0, MOST_PATIENCE) * if (isUrgent) 1.0 else UNHURRIED
	/** [work] when the [guide] came. */
	private var guidedFrom = 0

	/** Settled node on dry ground closest to a goal ([nearestGoal]; A* fallback when the cap is hit). */
	private var closestNode = -1
	private var closestDistance = Double.MAX_VALUE
	private var goalNode = -1

	/** Settled node at the border of the loaded world with the shortest way to the goal by what is known, and that way's cost. */
	private var borderNode = -1
	private var borderCost = Double.MAX_VALUE

	/** How much of [borderCost] is only there because no way leads on from that border by what is remembered. */
	private var borderDoubt = 0.0

	/** What the whole way costs by what is known when it [leadsOn]; null when it is remembered to lead to the goal. */
	val promise: Double?
		get() = when {
			!leadsOn -> null
			// What a memory has against a way does not count: only what was seen on this trip may end it.
			borderDoubt > 0.0 -> borderCost - borderDoubt
			memory?.isSure == true -> null
			else -> borderCost
		}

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
			leapsFrom = heuristic(start) * LEAP_DETOUR
			leapGain = heuristic(start) * LEAP_GAIN
			push(node, remaining(start, 0.0))
		}
	}

	/** Runs up to [budget] node expansions; returns the status afterwards. */
	fun run(budget: Int): Status {
		var left = budget
		while (status == Status.RUNNING && left-- > 0) {
			if (counted >= asksAt) {
				askTheWay()
				continue
			}
			if (took >= looksAt) {
				looksAt = Int.MAX_VALUE
				if (stands?.map?.let(::isShutOff) == true) break
			}
			if (guide != null && leaps != null && hurries < HURRY.size && work - guidedFrom >= HURRY[hurries].work * patience) hurry()
			if (heapSize == 0 && !aside.isEmpty && borderNode < 0 && insteadNode < 0 && limit == Double.MAX_VALUE) goWithout()
			if (heapSize == 0) {
				if (hasGoal && borderNode < 0 && insteadNode < 0) giveUp()
				end()
				break
			}
			val key = heapKey[0]
			val node = pop()
			if (node >= 0 && closed[node]) continue
			val most = min(limit, min(weighted(borderNode, borderCost), weighted(insteadNode, insteadCost)))
			if (key >= most) {
				// What is only this dear for [moveCost] is still to be looked at: the rest of the heap is gone through for it.
				if (moveCost > 1.0 || climbCost > 1.0) {
					if ((if (node >= 0) cost[node] - dearer[node] + plainly(cellOf[node]) * weight else key - later[-1 - node].dearer) >= most) continue
				} else {
					end()
					break
				}
			}
			if (node < 0) {
				val took = leapWork(later[-1 - node])
				left -= took
				work += took
				continue
			}
			closed[node] = true
			settled++
			reached = cost[node]
			work++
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
			if (settled >= endsAt) {
				status = Status.EXHAUSTED
				break
			}
			expand(node, cell)
		}
		return status
	}

	/** What a way over [node] that costs [whole] by an estimate from there on is worth against the keys of the others. */
	private fun weighted(node: Int, whole: Double): Double {
		if (node < 0 || weight == 1.0) return whole
		val spent = cost[node] - dearer[node]
		return spent + (whole - spent) * weight
	}

	private fun end() {
		if (insteadCost <= borderCost && insteadCost < limit) goalNode = insteadNode
		status = if (found) Status.FOUND else Status.EXHAUSTED
		sawAll = !found && borderNode < 0 && limit == Double.MAX_VALUE
		// No way there, or only one out of the loaded world for a goal in it: does any lead there at all?
		if (hasGoal && !found && stands?.work() == 0 && goalCells.none { isUnknown(cells, BlockPos.getX(it), BlockPos.getY(it), BlockPos.getZ(it)) }) isShutOff(stands.map)
	}

	/** Runs to the end (tests, the unbounded reference search). */
	fun runAll(): Status {
		while (run(4096) == Status.RUNNING) Unit
		return status
	}

	private fun expand(node: Int, cell: Long) {
		if (!runUps.isEmpty()) runUps.remove(cell)?.forEach {
			it.node = node
			defer(it)
		}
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
			// In the water nothing is stepped up or fallen down.
			val price = if (moveKind == LiquidCells.SWIM) length else stepCost(length, moveKind, WalkCells.feetY(cells, target) - feet, WalkCells.stair(cells, target), physics)
			val passed = if (passing != null && BlockPos.getY(target) < y - 1) passing.invoke(BlockPos.getX(target), BlockPos.getZ(target), BlockPos.getY(target), y) else 0.0
			offer(node, inWater, target, moveKind, length, price + corner, 1.0, passed)
		}
		// Out of the water neither a climb nor a leap begins.
		if (inWater) return
		climbs?.from(x, y, z) { climb, price ->
			if (bannedEdges?.contains(edgeKey(cell, climb.to)) != true) {
				val passed = passing?.invoke(climb.x, climb.z, min(y, climb.toY), max(y, climb.toY)) ?: 0.0
				offer(node, false, climb.to, WalkClimb.CLIMB, price, price, climbCost, passed)
			}
		}
		if (edges == 0) return
		if (warps != null && hasGoal) Later(node, null, warps.price, edges, 0.0, warps = true).let { defer(it, warpKey(it)) }
		if (leaps == null) return
		val scan = Later(node, null, 0.0, edges, 0.0)
		defer(scan, scanKey(scan))
	}

	/** When the cell of [scan] is looked at for leaps: once nothing cheaper than one of them is left. */
	private fun scanKey(scan: Later): Double {
		val cell = cellOf[scan.node]
		val total = cost[scan.node]
		val least = checkNotNull(leaps).leastPrice + leapGain
		val straight = heuristic(cell)
		var key = max(total + straight + least * moveCost, leapsFrom)
		// With leaps the rest is no longer than without: mostly that is enough to know.
		guide?.let { if (total + it.onFoot(cell) - RUN_BACK > key) key = max(key, total + it.leaping(cell) * weight - RUN_BACK) }
		scan.dearer = key - max(total - dearer[scan.node] + (straight + least) * weight, leapsFrom)
		return key
	}

	/** What a way with a warp off the cell of [scan] costs at least. */
	private fun warpKey(scan: Later): Double = cost[scan.node] + leastWarped(heuristic(cellOf[scan.node])) * weight

	/** What the rest of a way costs at least that has a warp on it, [straight] from the goal. */
	private fun leastWarped(straight: Double): Double = warps?.let { max(straight, straight - it.reach + it.price) } ?: Double.POSITIVE_INFINITY

	/** What a way over [leap] from its start costs at least. */
	private fun leapKey(leap: Later): Double {
		val total = cost[leap.node] + leap.price * moveCost + penalty(checkNotNull(leap.leap).to, false)
		return total + remaining(leap.leap.to, total)
	}

	/**
	 * The goal is far, or hard to get to: from here on a [GoalGuide] says what the rest of a way costs at least, and the search looks
	 * at little more than the best one. Where nothing leads there it goes on without, to come as near as it can.
	 */
	private fun askTheWay() {
		asksAt = Int.MAX_VALUE
		val stands = stands?.takeIf { hasGoal } ?: return
		// What takes longer than the search has so far may well take longer than all of it. Others may be at it as well: it is asked again soon.
		if (stands.work() * LOOK_ODDS > counted) {
			asksAt = counted + ASK_AGAIN
			return
		}
		val map = stands.map
		val guide = GoalGuide(moveCost > 1.0 || climbCost > 1.0, leaps != null) { plain, leaping -> field(map, plain, leaping) }
		if (warps == null && guide.onFoot(start) == Double.POSITIVE_INFINITY && guide.leaping(start) == Double.POSITIVE_INFINITY) {
			if (!isShutOff(map)) giveUp()
			return
		}
		this.guide = guide
		guidedFrom = work
		looksAt = took + LOOK_AROUND
		sortAgain()
	}

	/** The [guide] takes leaps for possible that are none, so many ways look better than the best one is. From here on those that are nearly there come first. */
	private fun hurry() {
		weight = HURRY[hurries++].weight
		sortAgain()
	}

	private fun sortAgain() {
		val open = IntArrayList(heapNode, 0, heapSize)
		heapSize = 0
		takeUp(open)
	}

	/** After so much of this the [guide] is asked for. */
	private val counted: Int get() = if (warping) settled else work

	/** What the search took so far, in cells, but for the leaps it only looked for. */
	private val took: Int get() = settled + (leaps?.flown ?: 0) * LEAP_FLIGHT_WORK
	/** From then on it looks whether it [isShutOff]. */
	private var looksAt = Int.MAX_VALUE
	private var hasLookedAround = false

	/** The goals lie in a [pocket], and then the search is over: from there that is quickly told, while it would go through everything else before. */
	private fun isShutOff(map: StandMap): Boolean {
		// A warp may lead there from anywhere, and below a [limit] a way is known.
		if (hasLookedAround || lacksWarps || warps != null || limit < Double.MAX_VALUE) return false
		hasLookedAround = true
		val field = GoalField(map, physics, water?.least(physics.runSpeed), if (climbs == null) null else 1.0, null)
		if (!beginAtGoals(field, map)) return false
		val flown = leaps?.flown ?: 0
		var tried = 0
		pocket = field.pocket(start, pause) { from, to ->
			if (leaps == null) false else if (++tried > MOST_TRIED || leaps.flown - flown >= MOST_FLOWN) null else leaps.flies(from, to)
		}
		guided += field.settled
		// No reason to hurry.
		val spent = ((leaps?.flown ?: 0) - flown) * LEAP_FLIGHT_WORK
		work += spent
		guidedFrom += spent
		if (pocket == null) return false
		isHopeless = true
		borderNode = -1
		status = Status.EXHAUSTED
		return true
	}

	private fun giveUp() {
		isHopeless = true
		endsAt = min(maxNodes, settled + HOPELESS_NODES)
	}

	/** Where the [guide] led there is no way: the rest is looked at without one, to come as near to a goal as it goes. */
	private fun goWithout() {
		guide = null
		weight = 1.0
		giveUp()
		val open = IntArrayList(aside)
		aside.clear()
		takeUp(open)
	}

	/** Puts [nodes] of the heap back onto it, by what is known now. */
	private fun takeUp(nodes: IntArrayList) {
		for (at in 0 until nodes.size) {
			val node = nodes.getInt(at)
			if (node < 0) later[-1 - node].let { push(node, if (it.warps) warpKey(it) else if (it.leap == null) scanKey(it) else leapKey(it)) }
			else if (!closed[node]) push(node, cost[node] + remaining(cellOf[node], cost[node]))
		}
	}

	/** Called over and over while a field is made, which takes no look at the budget of [run]: whoever wants no way any more ends it with an exception. */
	var pause: () -> Unit = {}

	/** Places the fields of the [guide] looked at: ten of them take about as long as one cell of the search. */
	var guided = 0
		private set

	/** Nothing leads to a goal or on into the unknown, by the floors of the known world or as the search found out. */
	var isHopeless = false
		private set

	/** All cells a way leads from to a goal, or to what does [instead], when that is known and [start] is not among them: then none does from anywhere else either. */
	var pocket: LongSet? = null
		private set

	/** What the way to the goals, to a cell that does [instead] or to the border of the known world costs at least from everywhere; [plain]: without [moveCost] and [climbCost]. */
	private fun field(map: StandMap, plain: Boolean, leaping: Boolean): GoalField {
		val climbCost = if (climbs == null) null else if (plain) 1.0 else climbCost
		val field = GoalField(map, physics, water?.least(physics.runSpeed), climbCost, if (!leaping) null else if (plain) 1.0 else moveCost, towards = start)
		beginAtGoals(field, map)
		map.forEachBorder { cell, chunk -> field.begin(cell, beyondCost(cell, chunk)) }
		// Leaps are looked for from there on ([remaining]), and with them the rest is no longer: that field says it then.
		field.runTo(start, if (leaps != null && !leaping) leapsFrom else Double.MAX_VALUE, pause)
		guided += field.settled
		return field
	}

	/** False when neither a goal nor a cell that does [instead] is a place on the [map]. */
	private fun beginAtGoals(field: GoalField, map: StandMap): Boolean {
		var areKnown = true
		for (goal in goalCells) {
			var isKnown = field.begin(goal, 0.0)
			if (instead != null) map.forEachNear(goal, insteadWithin) { cell -> instead.invoke(cell).let { if (it < Double.MAX_VALUE && field.begin(cell, it)) isKnown = true } }
			if (!isKnown) areKnown = false
		}
		return areKnown
	}

	/** What is remembered of the ways to the goals beyond the loaded world. */
	private val memory: IslandMap.Way? by lazy(LazyThreadSafetyMode.NONE) {
		val island = stands?.island?.takeIf { hasGoal }
		val before = island?.looked ?: 0
		island?.way(goalCells, start, physics, climbs?.warps, water?.least(physics.runSpeed), beyondPrice, pause) { map, isSure ->
			GoalField(map, physics, water?.least(physics.runSpeed), if (climbs != null) 1.0 else null, null, towards = start).also { field ->
				beginAtGoals(field, map)
				if (!isSure) map.forEachBorder { cell, _ -> field.begin(cell, nearestGoal(cell) * beyondPrice) }
			}
		}.also { guided += (island?.looked ?: 0) - before }
	}

	/** [leap] from its start, which is settled. */
	private fun defer(leap: Later) {
		if (!improves(leap.node, checkNotNull(leap.leap), leap.price)) return
		leap.dearer = dearer[leap.node] + leap.price * (moveCost - 1.0)
		defer(leap, leapKey(leap))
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
		if (what.warps) return warpWork(what)
		val leaps = leaps ?: return 0
		val cell = cellOf[what.node]
		val leap = what.leap
		if (leap == null) {
			for (direction in 0 until 8) {
				if (what.edges and (1 shl direction) == 0) continue
				leaps.over(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell), direction, ::isClosed) { found, price ->
					if (bannedEdges?.contains(edgeKey(found.from, found.to)) == true) return@over
					// The run-up begins behind the edge, where the way may only lead later.
					val leap = Later(index.get(found.from), found, price, 0, 0.0)
					if (leap.node >= 0 && closed[leap.node]) defer(leap) else runUps.computeIfAbsent(found.from) { ArrayList() }.add(leap)
				}
			}
			return LEAP_SCAN_WORK
		}
		if (!improves(what.node, leap, what.price)) return 0
		if (leaps.flies(leap)) offer(what.node, false, leap.to, WalkLeap.LEAP, straight(cell, leap.to), what.price, moveCost)
		return LEAP_FLIGHT_WORK
	}

	/** Looks for the warps over the edges of the cell of [scan], from there or from a few cells before it; none on a way that has one. */
	private fun warpWork(scan: Later): Int {
		val warps = warps ?: return 0
		val cell = cellOf[scan.node]
		var at = scan.node
		while (at >= 0) {
			if (kind[at].toInt() == WalkWarp.WARP) return 0
			at = parent[at]
		}
		val least = cost[scan.node] - warps.reach + scan.price
		for (direction in 0 until 8) {
			if (scan.edges and (1 shl direction) == 0) continue
			warps.over(cell, direction, ::isClosed, { to -> index.get(to).let { it < 0 || !closed[it] && cost[it] > least } }) { from, to ->
				if (bannedEdges?.contains(edgeKey(from, to)) != true) offer(index.get(from), false, to, WalkWarp.WARP, scan.price, scan.price, 1.0)
			}
		}
		return LEAP_SCAN_WORK
	}

	private fun isClosed(cell: Long): Boolean = index.get(cell).let { it >= 0 && closed[it] }

	private fun improves(node: Int, leap: WalkLeap.Leap, price: Double): Boolean {
		val existing = index.get(leap.to)
		return existing < 0 || !closed[existing] && cost[existing] > cost[node] + price * moveCost + penalty(leap.to, false)
	}

	/** From [node], [inWater] or not, to [target], [length] blocks of way for [price], [times] over; what water there costs and the target's own [penalty] come on top. */
	private fun offer(node: Int, inWater: Boolean, target: Long, moveKind: Int, length: Double, price: Double, times: Double, passed: Double = 0.0) {
		val targetKind = if (water == null || !inWater && moveKind == WalkCells.WALK) LiquidCells.DRY else LiquidCells.kind(cells, target)
		val swims = targetKind == LiquidCells.WADE || targetKind == LiquidCells.FLOAT
		val penalty = penalty(target, swims) + passed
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
			push(existing, total + remaining(target, total))
		} else {
			val added = add(target, node, moveKind, total, blocks)
			dearer[added] = dear
			wet[added] = if (swims) wet[node] + length else 0.0
			push(added, total + remaining(target, total))
		}
	}

	/** The step from [node] in [direction] is none: if the chunk there is not loaded, the way may go on in it. */
	private fun lookBeyond(node: Int, x: Int, y: Int, z: Int, direction: Int) {
		val nx = x + WalkCells.DIRECTIONS_X[direction]
		val nz = z + WalkCells.DIRECTIONS_Z[direction]
		if (nx shr 4 == x shr 4 && nz shr 4 == z shr 4) return
		if (!isUnknown(cells, nx, y, nz)) return
		val chunk = ChunkPos.pack(nx shr 4, nz shr 4)
		val whole = cost[node] - dearer[node] + beyondCost(cellOf[node], chunk)
		if (whole >= borderCost) return
		borderCost = whole
		borderNode = node
		borderDoubt = if (known(cellOf[node], chunk) < Double.POSITIVE_INFINITY) 0.0 else doubt(chunk)
	}

	/** What the way from [cell] on through [chunk] (`ChunkPos.pack`), which is not loaded, to the goal costs: as it is remembered, or else as it is taken to be. */
	private fun beyondCost(cell: Long, chunk: Long): Double {
		val known = known(cell, chunk)
		if (known < Double.POSITIVE_INFINITY) return known
		return nearestGoal(cell) * beyondPrice + (if (seen.contains(chunk)) SEEN_COST else 0.0) + doubt(chunk)
	}

	/** What the way on from [cell] through [chunk] costs as it is remembered; infinite when none is. */
	private fun known(cell: Long, chunk: Long): Double =
		memory?.field?.beyond(cell, ChunkPos.getX(chunk) - (BlockPos.getX(cell) shr 4), ChunkPos.getZ(chunk) - (BlockPos.getZ(cell) shr 4)) ?: Double.POSITIVE_INFINITY

	/** No way through [chunk] is remembered, but the chunk is, or else a way: only for want of one that is. Without the map of an island that has one a chunk nobody knows is as good as any. */
	private fun doubt(chunk: Long): Double {
		val memory = memory ?: return 0.0
		val island = stands?.island ?: return 0.0
		return if (island.known(chunk) != null || memory.isSure && !island.lacksMap) SEEN_COST else 0.0
	}

	private fun penalty(cell: Long, swims: Boolean): Double {
		val cached = penalties.get(cell)
		if (cached >= 0) return cached / PENALTY_SCALE
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		val value = WalkCells.extra(cells, x, y, z, swims) + (floorCost?.invoke(x, y, z) ?: 0.0)
		penalties.put(cell, (value * PENALTY_SCALE).toInt())
		return value
	}

	/**
	 * What the way costs at least from [cell], [spent] on the way there: with a [guide] what that knows. Leaps are only looked for once
	 * no way is cheaper than [leapsFrom], so up to there the rest goes without them; of all that wait for that the best is first ([FIRST]),
	 * or else a cell would be settled by whichever way came there first. A warp leads where the [guide] knows of no way.
	 */
	private fun remaining(cell: Long, spent: Double): Double {
		val straight = heuristic(cell)
		val guide = guide ?: return straight
		return min(leastWarped(straight) * weight, guided(cell, spent, straight, guide))
	}

	private fun guided(cell: Long, spent: Double, straight: Double, guide: GoalGuide): Double {
		val onFoot = max(straight, guide.onFoot(cell))
		if (leaps == null || spent + onFoot <= leapsFrom) return onFoot
		val leaping = max(straight, guide.leaping(cell)) * weight
		return max(leaping, leapsFrom - spent + (spent + leaping) * FIRST)
	}

	/** The same without [moveCost] and [climbCost]. */
	private fun plainly(cell: Long): Double = max(heuristic(cell), guide?.plain(cell) ?: 0.0)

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

	/** The way [found] may cost a little more than the best one ([HURRY]). */
	val isHurried: Boolean get() = found && weight > 1.0

	/** What the way [found] costs from its [cell] on, to an end [instead] of a goal with what that costs. */
	fun rest(cell: Long): Double = index.get(cell).let { if (it < 0) 0.0 else (if (goalNode == insteadNode) insteadCost else cost[goalNode]) - cost[it] }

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

	/**
	 * The feet can also come back the way found to settled [cell]: nothing on it goes down farther than they step or jump up again, but for
	 * ladders and vines, and no leap leads over a gap but onto something higher. There may be another way back where this says no.
	 */
	fun leadsBack(cell: Long): Boolean {
		var node = index.get(cell)
		if (node < 0 || !closed[node]) return false
		val reach = max(physics.stepHeight, physics.jumpReach)
		while (parent[node] >= 0) {
			val from = parent[node]
			val kind = kind[node].toInt()
			val down = LiquidCells.feetY(cells, cellOf[from]) - LiquidCells.feetY(cells, cellOf[node])
			if (kind == WalkLeap.LEAP && down >= 0.0 || kind != WalkClimb.CLIMB && down > reach) return false
			node = from
		}
		return true
	}

	/** No goal found, but [partialPath] ends at the border of the loaded world, where the way may go on. */
	val leadsOn: Boolean get() = goalNode < 0 && borderNode >= 0 && borderCost - borderDoubt <= closestCost

	/** The search came to [maxNodes] before a goal, or a border nearer by what is known. */
	val isCut: Boolean get() = goalNode < 0 && settled >= maxNodes && !leadsOn && !isHopeless

	/**
	 * For a search that [isCut]: [partialPath] ends on the cell not settled yet over which the way to a goal looks shortest. From there
	 * the next one goes on, while the settled cell nearest to a goal is a dead end: everything around it is settled.
	 */
	fun endOpen() {
		borderCost = Double.MAX_VALUE
		borderDoubt = 0.0
		for (entry in 0 until heapSize) {
			val node = heapNode[entry]
			if (node < 0 || closed[node]) continue
			val whole = cost[node] - dearer[node] + if (guide == null) nearestGoal(cellOf[node]) * AROUND_COST else plainly(cellOf[node])
			if (whole >= borderCost) continue
			borderCost = whole
			borderNode = node
		}
		if (borderNode >= 0) closestNode = -1
	}

	/** Every cell the feet get to is known, no goal is among them and no way leads out. */
	val nowhere: Boolean get() = status == Status.EXHAUSTED && (settled < maxNodes || isHopeless) && !leadsOn && goalNode < 0

	/** The search went to every cell the feet get to: no goal is among them, and none leads out of the known world. One that ends early for a [pocket] does not know. */
	var sawAll = false
		private set

	/** What the way over the settled cell nearest to a goal would cost if it went straight on from there. */
	private val closestCost: Double
		get() = if (closestNode < 0 || status == Status.EXHAUSTED && (settled < maxNodes || isHopeless)) Double.MAX_VALUE else cost[closestNode] - dearer[closestNode] + closestDistance * beyondPrice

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
		if (key == Double.POSITIVE_INFINITY) {
			aside.add(node)
			return
		}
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
		/** So many cells are looked at before the [GoalGuide] is asked, which takes about as long as this: many ways are found before. */
		const val GUIDE_FROM = 3_000
		/** A search has to have taken so many times as long as what is still to be looked up for the guide. */
		private const val LOOK_ODDS = 2
		/** So many cells later it looks again whether that is done by now. */
		private const val ASK_AGAIN = 1_000
		/** After so much [work] by a [GoalGuide] the rest of a way counts so many times over: the way costs at most as many times what the best one does, mostly next to nothing more. */
		private val HURRY = arrayOf(Hurry(5_000, 1.2), Hurry(15_000, 1.5), Hurry(40_000, 2.0))
		/** Blocks a tick of a body for which that holds; a slower one takes longer for a longer way, and for it all comes later, at most so many times. */
		private const val HURRIED_SPEED = 1.1
		private const val MOST_PATIENCE = 3.0
		/** And so many times later for feet that are still on their way: a longer one costs them more than a longer search. */
		private const val UNHURRIED = 20.0
		/** After so much of a search by a [GoalGuide], in cells, it looks whether the goals lie in a [pocket]: most ways are found before. */
		private const val LOOK_AROUND = 5_000
		/** So many leaps are looked at, and flown, at most to find that out. */
		private const val MOST_TRIED = 5_000
		private const val MOST_FLOWN = 1_000
		/** So many cells are looked at for the place nearest to a goal once no way leads there. */
		private const val HOPELESS_NODES = 10_000

		/** Ticks a jump takes longer than running on. */
		private const val JUMP_TICKS = 8.0
		/** Ticks up a full block or slab, and up a stair, at least. */
		private const val STEP_TICKS = 1.0
		private const val STAIR_TICKS = 2.0
		/** What a step over a corner costs more than a diagonal one (blocks): the feet have to hit it, a short way around is as quick. */
		const val CORNER_COST = 1.5
		/** And a step over a gap in the floor: into it the body falls. */
		private const val GAP_COST = 3.0
		/** Floors this close (carpets, a snow layer) are level. */
		private const val LEVEL = 0.2

		/** What looking for the leaps of a cell, and flying one, takes in expanded cells. */
		private const val LEAP_SCAN_WORK = 4
		private const val LEAP_FLIGHT_WORK = 20
		/** Ways up to this many times the straight line are walked without a leap: they are planned at once, and people run on rather than hop. */
		private const val LEAP_DETOUR = 1.5
		/** A leap begins up to this much way before its edge, there and back. */
		private const val RUN_BACK = 12.0
		/** Tells apart what is as dear as [leapsFrom], by next to nothing. */
		private const val FIRST = 1.0E-4
		/** A leap saves at least this part of the straight line. */
		const val LEAP_GAIN = 0.15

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

		/**
		 * What a move over [length] blocks onto a floor [rise] blocks higher costs, a [stair] or not: the body stops for a tick at every rise
		 * (two of them on a stair), breaks its stride for a jump, and down it waits for the fall ([WalkPhysics.dropTicks] off an edge).
		 * Never less than the length, which keeps the heuristic admissible. [GoalField] has its prices from here too.
		 */
		fun stepCost(length: Double, moveKind: Int, rise: Double, stair: Boolean, physics: WalkPhysics): Double = when {
			moveKind == WalkCells.JUMP -> length + JUMP_TICKS * physics.runSpeed
			moveKind == WalkCells.DROP -> length + physics.dropTicks(-rise) * physics.runSpeed
			rise > LEVEL -> max(length, (if (stair) STAIR_TICKS else STEP_TICKS) * physics.runSpeed)
			rise < -LEVEL -> length - rise * WalkPhysics.STEP_DOWN_TICKS * physics.runSpeed
			else -> length
		}

		/** The world at ([x], [y], [z]) is not known. Well above too: a player in the way reads as unknown as well. */
		fun isUnknown(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
			cells.flags(x, y, z) and WarpBlocks.UNKNOWN != 0 && cells.flags(x, y + BEYOND_CHECK, z) and WarpBlocks.UNKNOWN != 0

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
