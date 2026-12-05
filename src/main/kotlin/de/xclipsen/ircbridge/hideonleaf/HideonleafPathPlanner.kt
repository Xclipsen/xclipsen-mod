package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.PASSABLE
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.UNKNOWN
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.WATER
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import org.slf4j.LoggerFactory
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal enum class HideonleafStepKind { WALK, ETHER, AOTV }

/** One move: [to] is the feet cell afterwards; teleports carry the planned rotation and etherwarp target block. */
internal class HideonleafStep(
	val kind: HideonleafStepKind,
	val to: Long,
	val target: Long = HideonleafRays.NONE,
	val yaw: Float = 0.0f,
	val pitch: Float = 0.0f,
	/** Instant transmission only: predicted feet position right after the teleport, before falling. */
	val landing: DoubleArray? = null,
)

internal class HideonleafGoal(val kind: Kind, val x: Int, val y: Int, val z: Int, val radius: Double) {
	enum class Kind {
		/** Etherwarp onto block (x, y, z); the goal node is its landing cell. */
		ETHER_ONTO,
		/** Reach a cell within [radius] of (x, y, z). */
		NEAR,
		/** Reach a cell within [radius] horizontally of (x, z); y is unknown. */
		NEAR_COLUMN,
	}
}

internal class HideonleafPlanRequest(
	val id: Long,
	val start: Long,
	/** Exact feet position of the player; used for the rays of the first expansion. */
	val startX: Double,
	val startY: Double,
	val startZ: Double,
	val goal: HideonleafGoal,
	val etherRange: Double,
	val aotvRange: Double,
	val allowEther: Boolean,
	val allowAotv: Boolean,
	/** Cells occupied by shulkers: solid for walking, never an etherwarp landing except for the goal. */
	val blocked: LongOpenHashSet,
	/** Walk cost per block relative to vanilla; lower when the player is fast (Speed). */
	val walkCostPerBlock: Double = 1.0,
	val etherwarpManaCost: Int = 90,
	val transmissionManaCost: Int = 45,
	val budgetMs: Long = DEFAULT_BUDGET_MS,
) {
	/**
	 * All planner costs are client ticks of wall-clock time. A teleport hop is the bot's aim, settle and click
	 * (6–10 ticks), the post-teleport settle and the replan that follows every hop, plus a small mana surcharge so
	 * a single instant transmission still beats an etherwarp when it is enough.
	 */
	val etherwarpCost: Double = ETHER_BASE_TICKS + etherwarpManaCost * MANA_TICKS
	val transmissionCost: Double = AOTV_BASE_TICKS + transmissionManaCost * MANA_TICKS

	/** Ticks per walked block: the bot's Speed clamp 0.5 maps to about 0.28 blocks per tick in rough terrain. */
	val walkTicksPerBlock: Double = walkCostPerBlock * WALK_TICKS_PER_COST

	val cancelled = AtomicBoolean(false)

	companion object {
		const val DEFAULT_BUDGET_MS = 400L

		private const val ETHER_BASE_TICKS = 15.0
		private const val AOTV_BASE_TICKS = 13.0
		private const val MANA_TICKS = 0.04
		private const val WALK_TICKS_PER_COST = 1.0 / 0.14
	}
}

internal class HideonleafPlan(
	val id: Long,
	val steps: List<HideonleafStep>,
	val complete: Boolean,
	val expanded: Int,
	val millis: Long,
)

/**
 * Weighted A* over standing cells with walk, etherwarp and instant-transmission edges, run on one bounded background
 * thread against a [HideonleafSnapshotView]. Costs are ticks; the heuristic is an admissible tick lower bound that
 * the search inflates by [HEURISTIC_WEIGHT]. Returns the partial path to the node with the least remaining
 * heuristic when the budget runs out.
 */
internal object HideonleafPathPlanner {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/hideonleaf")
	private val executor = ThreadPoolExecutor(
		1,
		1,
		0L,
		TimeUnit.MILLISECONDS,
		ArrayBlockingQueue(1),
		{ runnable -> Thread(runnable, "xclipsen-hideonleaf-planner").apply { isDaemon = true } },
		ThreadPoolExecutor.DiscardOldestPolicy(),
	)

	/** Queues the request; the callback runs on the client thread. Returns false when the executor is shut down. */
	fun submit(request: HideonleafPlanRequest, view: HideonleafSnapshotView, callback: (HideonleafPlan) -> Unit): Boolean {
		return try {
			executor.execute {
				if (request.cancelled.get()) return@execute
				val plan = try {
					plan(request, view)
				} catch (exception: Exception) {
					LOGGER.warn("Hideonleaf planner failed", exception)
					HideonleafPlan(request.id, emptyList(), false, 0, 0L)
				}
				Minecraft.getInstance().execute { callback(plan) }
			}
			true
		} catch (_: RejectedExecutionException) {
			false
		}
	}

	fun shutdown() {
		executor.shutdownNow()
	}

	fun plan(request: HideonleafPlanRequest, cells: HideonleafCells): HideonleafPlan {
		val plan = Search(request, cells, System.nanoTime()).run()
		LOGGER.debug(
			"Hideonleaf plan {}: complete={}, steps={}, expanded={}, {} ms",
			plan.id, plan.complete, plan.steps.size, plan.expanded, plan.millis,
		)
		return plan
	}

	/**
	 * One search. Nodes live in parallel primitive arrays indexed by an int id; the open list is a binary heap of
	 * (f, node, g-at-push) with lazy deletion, so the hot loop allocates nothing per node.
	 */
	private class Search(private val request: HideonleafPlanRequest, private val cells: HideonleafCells, private val startedAt: Long) {
		private val goal = request.goal
		private val blocked = request.blocked
		private val etherOnto = goal.kind == HideonleafGoal.Kind.ETHER_ONTO
		private val goalTarget = if (etherOnto) BlockPos.asLong(goal.x, goal.y, goal.z) else HideonleafRays.NONE
		private val goalCell = if (etherOnto) HideonleafRays.etherwarpLanding(cells, goalTarget) else HideonleafRays.NONE
		private val goalCenterX = goal.x + 0.5
		private val goalCenterZ = goal.z + 0.5

		// Heuristic: lowerBound[d] is the cheapest relaxed cost to cover d blocks with any mix of edges.
		private val walkRate = min(request.walkTicksPerBlock, DROP_TICKS)
		private val etherReach = ceil(request.etherRange + ETHER_REACH_SLACK).toInt()
		private val aotvReach = ceil(request.aotvRange + AOTV_REACH_SLACK).toInt()
		private val lowerBound = DoubleArray(LOWER_BOUND_SIZE)
		private var minRate = walkRate

		private val index = Long2IntOpenHashMap(4096).apply { defaultReturnValue(-1) }
		private var count = 0
		private var pos = LongArray(INITIAL_NODES)
		private var g = DoubleArray(INITIAL_NODES)
		private var h = DoubleArray(INITIAL_NODES)
		private var parent = IntArray(INITIAL_NODES)
		private var kind = ByteArray(INITIAL_NODES)
		private var target = LongArray(INITIAL_NODES)
		private var yaw = FloatArray(INITIAL_NODES)
		private var pitch = FloatArray(INITIAL_NODES)
		private var closed = BooleanArray(INITIAL_NODES)
		private var landing = arrayOfNulls<DoubleArray>(INITIAL_NODES)

		private var heapSize = 0
		private var heapNode = IntArray(INITIAL_NODES)
		private var heapF = DoubleArray(INITIAL_NODES)
		private var heapG = DoubleArray(INITIAL_NODES)

		private val landings = LongOpenHashSet()
		private var best = 0
		private var goalNode = -1
		private var expanded = 0

		init {
			for (distance in 1 until LOWER_BOUND_SIZE) {
				var value = lowerBound[distance - 1] + walkRate
				if (request.allowEther) value = min(value, request.etherwarpCost + lowerBound[max(0, distance - etherReach)])
				if (request.allowAotv) value = min(value, request.transmissionCost + lowerBound[max(0, distance - aotvReach)])
				lowerBound[distance] = value
			}
			if (request.allowEther) minRate = min(minRate, request.etherwarpCost / etherReach)
			if (request.allowAotv) minRate = min(minRate, request.transmissionCost / aotvReach)
		}

		fun run(): HideonleafPlan {
			// A direct shot from the exact start eye needs no search at all.
			if (etherOnto && request.allowEther) {
				val aim = HideonleafRays.aimAt(
					cells, request.startX, request.startY + HideonleafRays.SNEAK_EYE_HEIGHT, request.startZ, goalTarget, request.etherRange,
				)
				if (aim != null) {
					return finish(listOf(HideonleafStep(HideonleafStepKind.ETHER, goalCell, goalTarget, aim[0], aim[1])), true)
				}
			}

			val deadline = startedAt + request.budgetMs * 1_000_000L
			val start = addNode(request.start)
			g[start] = 0.0
			parent[start] = -1
			push(start, HEURISTIC_WEIGHT * h[start], 0.0)
			if (isGoalCell(request.start)) goalNode = start
			var reached = -1
			while (heapSize > 0) {
				if (System.nanoTime() > deadline || request.cancelled.get()) break
				if (expanded >= MAX_EXPANSIONS || count >= MAX_NODES) break
				val node = pop()
				if (node < 0) continue
				if (node == goalNode) {
					reached = node
					break
				}
				closed[node] = true
				expanded++
				expand(node)
			}

			// A generated goal is a valid (if not proven best) complete path; otherwise use the best progress.
			val end = when {
				reached >= 0 -> reached
				goalNode >= 0 -> goalNode
				else -> best
			}
			return finish(reconstruct(end), end == goalNode)
		}

		private fun finish(steps: List<HideonleafStep>, complete: Boolean): HideonleafPlan =
			HideonleafPlan(request.id, steps, complete, expanded, (System.nanoTime() - startedAt) / 1_000_000L)

		private fun reconstruct(end: Int): List<HideonleafStep> {
			val steps = ArrayList<HideonleafStep>()
			var cursor = end
			while (parent[cursor] >= 0 && steps.size < count) {
				steps += HideonleafStep(
					STEP_KINDS[kind[cursor].toInt()], pos[cursor], target[cursor], yaw[cursor], pitch[cursor], landing[cursor],
				)
				cursor = parent[cursor]
			}
			steps.reverse()
			return steps
		}

		private fun expand(node: Int) {
			val cell = pos[node]
			val x = BlockPos.getX(cell)
			val y = BlockPos.getY(cell)
			val z = BlockPos.getZ(cell)
			val isStart = node == 0
			val originX = if (isStart) request.startX else x + 0.5
			val originY = if (isStart) request.startY else y.toDouble()
			val originZ = if (isStart) request.startZ else z + 0.5
			expandWalk(node, x, y, z)
			if (request.allowEther) {
				if (etherOnto) tryGoalShot(node, originX, originY, originZ)
				landings.clear()
				expandEtherFan(node, originX, originY, originZ)
			}
			if (request.allowAotv) {
				landings.clear()
				expandAotv(node, originX, originY, originZ)
			}
		}

		/**
		 * The final hop: a cheap distance check, then the same face-point aim the bot uses before clicking. The goal
		 * cell is a shulker and therefore in [blocked]; this is the only edge that may land there.
		 */
		private fun tryGoalShot(node: Int, originX: Double, originY: Double, originZ: Double) {
			val eyeY = originY + HideonleafRays.SNEAK_EYE_HEIGHT
			val dx = goalCenterX - originX
			val dy = goal.y + 0.5 - eyeY
			val dz = goalCenterZ - originZ
			val reach = request.etherRange + GOAL_AIM_SLACK
			if (dx * dx + dy * dy + dz * dz > reach * reach) return
			val aim = HideonleafRays.aimAt(cells, originX, eyeY, originZ, goalTarget, request.etherRange) ?: return
			relax(node, goalCell, request.etherwarpCost, HideonleafStepKind.ETHER, goalTarget, aim[0], aim[1], null)
		}

		private fun expandWalk(node: Int, x: Int, y: Int, z: Int) {
			val perBlock = request.walkTicksPerBlock
			for (direction in DIRECTIONS) {
				val nx = x + direction[0]
				val nz = z + direction[1]
				val diagonal = direction[0] != 0 && direction[1] != 0
				val length = if (diagonal) DIAGONAL else 1.0
				if (diagonal && (!isOpen(x + direction[0], y, z) || !isOpen(x, y, z + direction[1]))) continue
				if (standable(nx, y, nz)) {
					relax(node, BlockPos.asLong(nx, y, nz), walkCost(nx, y, nz, length, perBlock), HideonleafStepKind.WALK)
					continue
				}
				if (isOpen(nx, y, nz)) {
					// Walk off the edge and drop up to MAX_DROP blocks.
					var drop = 1
					while (drop <= MAX_DROP) {
						val feet = cells.flags(nx, y - drop, nz)
						if (feet and UNKNOWN != 0 || feet and PASSABLE == 0 || blocked.contains(BlockPos.asLong(nx, y - drop, nz))) break
						if (standable(nx, y - drop, nz)) {
							relax(node, BlockPos.asLong(nx, y - drop, nz), walkCost(nx, y, nz, length, perBlock) + drop * DROP_TICKS, HideonleafStepKind.WALK)
							break
						}
						drop++
					}
					continue
				}
				// Jump up one block, orthogonal only, with head room above the start.
				if (!diagonal && standable(nx, y + 1, nz) && cells.flags(x, y + 2, z) and PASSABLE != 0) {
					relax(node, BlockPos.asLong(nx, y + 1, nz), walkCost(nx, y, nz, length, perBlock) + JUMP_TICKS, HideonleafStepKind.WALK)
				}
			}
		}

		private fun expandEtherFan(node: Int, originX: Double, originY: Double, originZ: Double) {
			val eyeY = originY + HideonleafRays.SNEAK_EYE_HEIGHT
			val goalDx = goalCenterX - originX
			val goalDz = goalCenterZ - originZ
			val goalHorizontal = sqrt(goalDx * goalDx + goalDz * goalDz)
			val prune = goalHorizontal > PRUNE_MIN_DISTANCE
			val gx = if (goalHorizontal > 1.0E-6) goalDx / goalHorizontal else 0.0
			val gz = if (goalHorizontal > 1.0E-6) goalDz / goalHorizontal else 0.0
			val fan = HideonleafRays.FAN
			for (i in fan.indices) {
				val ray = fan[i]
				if (prune && abs(ray.pitch) < PRUNE_MAX_PITCH && ray.hx * gx + ray.hz * gz < PRUNE_MIN_DOT) continue
				val hit = HideonleafRays.etherwarpTarget(cells, originX, eyeY, originZ, ray.dx, ray.dy, ray.dz, request.etherRange)
				if (hit != HideonleafRays.NONE) etherEdge(node, hit, ray.yaw, ray.pitch)
			}
		}

		private fun etherEdge(node: Int, hit: Long, rayYaw: Float, rayPitch: Float) {
			// The goal block is only taken through tryGoalShot, whose aim the bot can reproduce.
			if (hit == goalTarget) return
			val cell = HideonleafRays.etherwarpLanding(cells, hit)
			if (cell == pos[node] || cell == goalCell || !landings.add(cell)) return
			if (blocked.contains(cell) || blocked.contains(BlockPos.offset(cell, 0, 1, 0))) return
			val cost = request.etherwarpCost + distance(pos[node], cell) * ETHER_DISTANCE_TICKS
			relax(node, cell, cost, HideonleafStepKind.ETHER, hit, rayYaw, rayPitch, null)
		}

		private fun expandAotv(node: Int, originX: Double, originY: Double, originZ: Double) {
			val goalDx = goalCenterX - originX
			val goalDz = goalCenterZ - originZ
			val goalHorizontal = sqrt(goalDx * goalDx + goalDz * goalDz)
			val prune = goalHorizontal > PRUNE_MIN_DISTANCE
			val gx = if (goalHorizontal > 1.0E-6) goalDx / goalHorizontal else 0.0
			val gz = if (goalHorizontal > 1.0E-6) goalDz / goalHorizontal else 0.0
			for (i in AOTV_FAN.indices) {
				val ray = AOTV_FAN[i]
				if (prune && abs(ray.pitch) < PRUNE_MAX_PITCH && ray.hx * gx + ray.hz * gz < PRUNE_MIN_DOT) continue
				val predicted = HideonleafAotv.predict(
					cells, originX, originY, originZ, HideonleafRays.STAND_EYE_HEIGHT, ray.dx, ray.dy, ray.dz, request.aotvRange,
				) ?: continue
				val lx = floor(predicted[0]).toInt()
				val lz = floor(predicted[2]).toInt()
				val ly = HideonleafRays.settle(cells, lx, floor(predicted[1]).toInt(), lz) ?: continue
				val cell = BlockPos.asLong(lx, ly, lz)
				if (cell == pos[node] || cell == goalCell || !landings.add(cell)) continue
				if (blocked.contains(cell) || blocked.contains(BlockPos.offset(cell, 0, 1, 0))) continue
				relax(node, cell, request.transmissionCost, HideonleafStepKind.AOTV, HideonleafRays.NONE, ray.yaw, ray.pitch, predicted)
			}
		}

		private fun relax(
			from: Int,
			to: Long,
			cost: Double,
			stepKind: HideonleafStepKind,
			stepTarget: Long = HideonleafRays.NONE,
			stepYaw: Float = 0.0f,
			stepPitch: Float = 0.0f,
			stepLanding: DoubleArray? = null,
		) {
			val candidate = g[from] + cost
			var node = index.get(to)
			if (node >= 0) {
				if (closed[node] || candidate >= g[node]) return
			} else {
				node = addNode(to)
			}
			g[node] = candidate
			parent[node] = from
			kind[node] = stepKind.ordinal.toByte()
			target[node] = stepTarget
			yaw[node] = stepYaw
			pitch[node] = stepPitch
			landing[node] = stepLanding
			push(node, candidate + HEURISTIC_WEIGHT * h[node], candidate)
			if (isGoalCell(to) && (goalNode < 0 || goalNode == node || candidate < g[goalNode])) goalNode = node
			if (h[node] < h[best] || (h[node] == h[best] && candidate < g[best])) best = node
		}

		private fun addNode(cell: Long): Int {
			if (count == pos.size) growNodes()
			val node = count++
			pos[node] = cell
			g[node] = Double.MAX_VALUE
			h[node] = heuristic(cell)
			parent[node] = -1
			closed[node] = false
			landing[node] = null
			index.put(cell, node)
			return node
		}

		private fun growNodes() {
			val size = pos.size * 2
			pos = pos.copyOf(size)
			g = g.copyOf(size)
			h = h.copyOf(size)
			parent = parent.copyOf(size)
			kind = kind.copyOf(size)
			target = target.copyOf(size)
			yaw = yaw.copyOf(size)
			pitch = pitch.copyOf(size)
			closed = closed.copyOf(size)
			landing = landing.copyOf(size)
		}

		/** Heap order: lower f first, deeper (higher g) first on ties so equal-f plateaus resolve towards the goal. */
		private fun before(f1: Double, g1: Double, f2: Double, g2: Double): Boolean = f1 < f2 || (f1 == f2 && g1 > g2)

		private fun push(node: Int, f: Double, gAtPush: Double) {
			if (heapSize == heapNode.size) {
				val size = heapNode.size * 2
				heapNode = heapNode.copyOf(size)
				heapF = heapF.copyOf(size)
				heapG = heapG.copyOf(size)
			}
			var i = heapSize++
			while (i > 0) {
				val up = (i - 1) ushr 1
				if (!before(f, gAtPush, heapF[up], heapG[up])) break
				heapNode[i] = heapNode[up]
				heapF[i] = heapF[up]
				heapG[i] = heapG[up]
				i = up
			}
			heapNode[i] = node
			heapF[i] = f
			heapG[i] = gAtPush
		}

		/** Pops the heap top; returns -1 for stale entries (closed, or superseded by a cheaper push). */
		private fun pop(): Int {
			val node = heapNode[0]
			val gAtPush = heapG[0]
			val last = --heapSize
			if (last > 0) {
				val lastNode = heapNode[last]
				val lastF = heapF[last]
				val lastG = heapG[last]
				var i = 0
				while (true) {
					var child = 2 * i + 1
					if (child >= last) break
					if (child + 1 < last && before(heapF[child + 1], heapG[child + 1], heapF[child], heapG[child])) child++
					if (!before(heapF[child], heapG[child], lastF, lastG)) break
					heapNode[i] = heapNode[child]
					heapF[i] = heapF[child]
					heapG[i] = heapG[child]
					i = child
				}
				heapNode[i] = lastNode
				heapF[i] = lastF
				heapG[i] = lastG
			}
			return if (closed[node] || gAtPush > g[node]) -1 else node
		}

		private fun isOpen(x: Int, y: Int, z: Int): Boolean {
			val feet = cells.flags(x, y, z)
			val head = cells.flags(x, y + 1, z)
			if ((feet or head) and UNKNOWN != 0) return false
			if (feet and PASSABLE == 0 || head and PASSABLE == 0) return false
			return !blocked.contains(BlockPos.asLong(x, y, z)) && !blocked.contains(BlockPos.asLong(x, y + 1, z))
		}

		private fun standable(x: Int, y: Int, z: Int): Boolean =
			HideonleafRays.isStandable(cells, x, y, z) &&
				!blocked.contains(BlockPos.asLong(x, y, z)) &&
				!blocked.contains(BlockPos.asLong(x, y + 1, z))

		private fun walkCost(x: Int, y: Int, z: Int, length: Double, perBlock: Double): Double {
			val water = cells.flags(x, y, z) and WATER != 0
			return length * perBlock * if (water) WATER_FACTOR else 1.0
		}

		private fun isGoalCell(cell: Long): Boolean = when (goal.kind) {
			HideonleafGoal.Kind.ETHER_ONTO -> cell == goalCell
			HideonleafGoal.Kind.NEAR -> distanceTo(cell, horizontal = false) <= goal.radius
			HideonleafGoal.Kind.NEAR_COLUMN -> distanceTo(cell, horizontal = true) <= goal.radius
		}

		/**
		 * Admissible tick lower bound. For ETHER_ONTO every non-goal node still needs the final etherwarp, which can
		 * start up to range + [GOAL_REACH_SLACK] from the goal block; the rest is covered by [lowerBound].
		 */
		private fun heuristic(cell: Long): Double = when (goal.kind) {
			HideonleafGoal.Kind.ETHER_ONTO -> if (cell == goalCell) {
				0.0
			} else {
				val dx = BlockPos.getX(cell) + 0.5 - goalCenterX
				val dy = BlockPos.getY(cell) - (goal.y + 0.5)
				val dz = BlockPos.getZ(cell) + 0.5 - goalCenterZ
				val remaining = sqrt(dx * dx + dy * dy + dz * dz)
				if (request.allowEther) {
					request.etherwarpCost + bound(remaining - request.etherRange - GOAL_REACH_SLACK)
				} else {
					bound(remaining)
				}
			}
			HideonleafGoal.Kind.NEAR -> bound(distanceTo(cell, horizontal = false) - goal.radius)
			HideonleafGoal.Kind.NEAR_COLUMN -> bound(distanceTo(cell, horizontal = true) - goal.radius)
		}

		private fun bound(remaining: Double): Double {
			if (remaining <= 0.0) return 0.0
			val whole = remaining.toInt()
			if (whole < LOWER_BOUND_SIZE) return lowerBound[whole]
			val last = LOWER_BOUND_SIZE - 1
			return lowerBound[last] + (remaining - last) * minRate
		}

		private fun distanceTo(cell: Long, horizontal: Boolean): Double {
			val dx = (BlockPos.getX(cell) - goal.x).toDouble()
			val dy = if (horizontal) 0.0 else (BlockPos.getY(cell) - goal.y).toDouble()
			val dz = (BlockPos.getZ(cell) - goal.z).toDouble()
			return sqrt(dx * dx + dy * dy + dz * dz)
		}
	}

	private fun distance(a: Long, b: Long): Double {
		val dx = (BlockPos.getX(a) - BlockPos.getX(b)).toDouble()
		val dy = (BlockPos.getY(a) - BlockPos.getY(b)).toDouble()
		val dz = (BlockPos.getZ(a) - BlockPos.getZ(b)).toDouble()
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	/**
	 * Inflation of the admissible heuristic: plans cost at most 1.5× the optimum, but the search heads for the goal
	 * instead of proving optimality across every teleport-reachable node, which the budget cannot afford.
	 */
	private const val HEURISTIC_WEIGHT = 1.5

	/** Max feet-to-feet distance of one etherwarp beyond its range: eye height, block extent, start offset. */
	private const val ETHER_REACH_SLACK = 5.0

	/** Max feet-to-feet distance of one instant transmission beyond its range, including the allowed fall. */
	private const val AOTV_REACH_SLACK = 8.0

	/** Feet-cell-to-goal-block-centre distance beyond range from which the final etherwarp may still connect. */
	private const val GOAL_REACH_SLACK = 3.2

	/** Eye-to-goal-centre distance beyond range at which aiming at the goal block is still worth trying. */
	private const val GOAL_AIM_SLACK = 0.9
	private const val WATER_FACTOR = 3.0
	private const val JUMP_TICKS = 3.0
	private const val DROP_TICKS = 2.0
	private const val ETHER_DISTANCE_TICKS = 0.01
	private const val DIAGONAL = 1.4142135623730951
	private const val MAX_DROP = 3
	private const val MAX_EXPANSIONS = 20_000
	private const val MAX_NODES = 400_000
	private const val INITIAL_NODES = 4096
	private const val LOWER_BOUND_SIZE = 512
	private const val PRUNE_MIN_DISTANCE = 10.0
	private const val PRUNE_MAX_PITCH = 65.0f
	private const val PRUNE_MIN_DOT = 0.17
	private val STEP_KINDS = HideonleafStepKind.entries.toTypedArray()
	private val DIRECTIONS = arrayOf(
		intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1),
		intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1),
	)
	private val AOTV_FAN: List<HideonleafRays.FanRay> = buildList {
		val straightUp = HideonleafRays.look(0.0f, -90.0f)
		add(HideonleafRays.FanRay(0.0f, -90.0f, straightUp[0], straightUp[1], straightUp[2]))
		for (pitch in floatArrayOf(-70.0f, -50.0f, -32.0f, -16.0f, -4.0f, 10.0f, 28.0f, 50.0f)) {
			var yaw = -180.0f
			while (yaw < 180.0f) {
				val direction = HideonleafRays.look(yaw, pitch)
				add(HideonleafRays.FanRay(yaw, pitch, direction[0], direction[1], direction[2]))
				yaw += 22.5f
			}
		}
	}
}
