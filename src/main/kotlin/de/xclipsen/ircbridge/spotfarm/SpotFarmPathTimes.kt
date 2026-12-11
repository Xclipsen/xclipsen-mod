package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.NoGoColumns
import de.xclipsen.ircbridge.automation.travel.PathTimes
import it.unimi.dsi.fastutil.ints.Int2DoubleOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap
import kotlin.math.sqrt

/**
 * The target choice's path times (decision 22): one request per scan interval, run on the travel planner's thread as a
 * path-time request (`TravelPlanner.submitPathTimes`, never displacing a route request). It floods the standable
 * cells of the farm area from the player's feet ([PathTimes]) for each candidate's walking time to its reach, floods
 * from the best few candidates for the times between them, and orders the next [SpotFarmChain.LENGTH] of them
 * ([SpotFarmChain]). Where a flood does not reach (an unknown cell, the expansion cap), the straight line stands in.
 * [compute] is pure: the world comes in as [WarpCells] (the snapshot's view on the planner thread, a fake in the tests).
 */
internal object SpotFarmPathTimes {
	/** Expansion cap of one flood; the player's and at most [PAIR_FLOODS] candidates' floods per request. */
	const val MAX_EXPANSIONS = 4_000
	const val PAIR_FLOODS = 4
	/** A request's own budget on the planner thread. */
	const val BUDGET_NANOS = 15_000_000L
	/** A result older than this many scan intervals is not used (the straight line stands in). */
	const val FRESH_SCANS = 3
	/** The flood box: the farm area's bounds grown by this much. */
	const val BOUNDS_MARGIN = 4

	/** One eligible candidate as the client thread saw it. */
	class Mob(val id: Int, val priority: Int, val x: Double, val y: Double, val z: Double, val bonusTicks: Double)

	class Request(
		val scanTick: Long,
		val playerX: Double,
		val playerY: Double,
		val playerZ: Double,
		val playerYaw: Float,
		/** Best first (priority, then straight distance); at most [SpotFarmChain.MAX_NODES] enter the chain. */
		val mobs: List<Mob>,
		val bounds: PathTimes.Bounds,
		val ticksPerBlock: Double,
		/** Blocks the attack reaches: a mob counts as reached this far before its cell. */
		val reach: Double,
		val autostep: Boolean,
		val noGo: NoGoColumns = NoGoColumns.NONE,
	)

	class Result(
		val scanTick: Long,
		/** Ticks from the player to each candidate's reach (path or straight line). */
		val walkTicks: Int2DoubleOpenHashMap,
		val chain: SpotFarmChain.Chain,
		/** Candidates the floods did not reach (the straight line stood in). */
		val fallbacks: Int,
		val expanded: Int,
		val truncated: Boolean,
		val micros: Long,
	) {
		fun ticksTo(id: Int): Double? = if (walkTicks.containsKey(id)) walkTicks.get(id) else null
	}

	/** Runs [request] against [cells] within [budgetNanos] (the floods keep what they reached when it runs out). */
	fun compute(request: Request, cells: WarpCells, budgetNanos: Long = BUDGET_NANOS): Result {
		val startNanos = System.nanoTime()
		val tpb = request.ticksPerBlock
		val reachTicks = request.reach * tpb
		val times = PathTimes(cells, request.bounds, tpb, request.autostep, request.noGo, MAX_EXPANSIONS, startNanos + budgetNanos)
		val playerCell = PathTimes.feetCell(cells, request.playerX, request.playerY, request.playerZ, request.noGo)
		val fromPlayer = playerCell?.let(times::flood)
		val mobCells = LongArray(request.mobs.size) { index ->
			val mob = request.mobs[index]
			PathTimes.feetCell(cells, mob.x, mob.y, mob.z, request.noGo) ?: Long.MIN_VALUE
		}
		val walk = Int2DoubleOpenHashMap(request.mobs.size)
		var fallbacks = 0
		for ((index, mob) in request.mobs.withIndex()) {
			val path = fromPlayer?.let { reached(it, mobCells[index]) }
			if (path == null) fallbacks++
			val ticks = path ?: straight(request.playerX, request.playerZ, mob.x, mob.z) * tpb
			walk.put(mob.id, (ticks - reachTicks).coerceAtLeast(0.0))
		}
		val nodes = request.mobs.take(SpotFarmChain.MAX_NODES)
		val floods = arrayOfNulls<Long2DoubleOpenHashMap>(nodes.size)
		for (index in 0 until minOf(nodes.size, PAIR_FLOODS)) {
			if (System.nanoTime() - startNanos > budgetNanos) break
			val cell = mobCells[index]
			if (cell != Long.MIN_VALUE) floods[index] = times.flood(cell)
		}
		val chain = SpotFarmChain.order(
			nodes.map { SpotFarmChain.Node(it.id, it.priority, it.x, it.z, walk.get(it.id), it.bonusTicks) },
			request.playerX, request.playerZ, request.playerYaw,
			pairTicks = { from, to ->
				val ticks = floods[from]?.let { reached(it, mobCells[to]) }
					?: straight(nodes[from].x, nodes[from].z, nodes[to].x, nodes[to].z) * tpb
				(ticks - reachTicks).coerceAtLeast(0.0)
			},
		)
		return Result(request.scanTick, walk, chain, fallbacks, times.expanded, times.truncated, (System.nanoTime() - startNanos) / 1_000L)
	}

	/** Ticks the flood found to [cell], or null (not reached, or no cell). */
	private fun reached(flood: Long2DoubleOpenHashMap, cell: Long): Double? {
		if (cell == Long.MIN_VALUE) return null
		val ticks = flood.get(cell)
		return if (ticks.isNaN()) null else ticks
	}

	private fun straight(x1: Double, z1: Double, x2: Double, z2: Double): Double {
		val dx = x2 - x1
		val dz = z2 - z1
		return sqrt(dx * dx + dz * dz)
	}

	/** The flood box for [area] and the player's feet cell. */
	fun bounds(area: SpotFarmArea, playerX: Int, playerY: Int, playerZ: Int): PathTimes.Bounds {
		var minX = playerX
		var minY = playerY
		var minZ = playerZ
		var maxX = playerX
		var maxY = playerY
		var maxZ = playerZ
		for (box in area.boxes) {
			minX = minOf(minX, box.minX - BOUNDS_MARGIN)
			minY = minOf(minY, box.minY - BOUNDS_MARGIN)
			minZ = minOf(minZ, box.minZ - BOUNDS_MARGIN)
			maxX = maxOf(maxX, box.maxX + BOUNDS_MARGIN)
			maxY = maxOf(maxY, box.maxY + BOUNDS_MARGIN)
			maxZ = maxOf(maxZ, box.maxZ + BOUNDS_MARGIN)
		}
		return PathTimes.Bounds(minX, minY, minZ, maxX, maxY, maxZ)
	}
}
