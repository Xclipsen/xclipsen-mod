package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.PASSABLE
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.UNKNOWN
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.WATER
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import org.slf4j.LoggerFactory
import java.util.PriorityQueue
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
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
	/** Walk cost per block; lower when the player is fast (Speed). */
	val walkCostPerBlock: Double = 1.0,
	val etherwarpManaCost: Int = 90,
	val transmissionManaCost: Int = 45,
	val budgetMs: Long = DEFAULT_BUDGET_MS,
) {
	val etherwarpCost: Double = ETHER_BASE_COST + etherwarpManaCost * MANA_COST_FACTOR
	val transmissionCost: Double = AOTV_BASE_COST + transmissionManaCost * MANA_COST_FACTOR

	val cancelled = AtomicBoolean(false)

	companion object {
		const val DEFAULT_BUDGET_MS = 400L

		// Costs: walking ~1 per block at normal speed; a teleport costs its handling time plus 0.02 per mana point, so
		// instant transmission chains win over walking beyond a few blocks and etherwarp wins for long jumps.
		private const val MANA_COST_FACTOR = 0.02
		private const val ETHER_BASE_COST = 6.0
		private const val AOTV_BASE_COST = 3.0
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
 * A* over standing cells with walk, etherwarp and instant-transmission edges, run on one bounded background
 * thread against a [HideonleafSnapshotView]. Returns the best partial path when the budget runs out.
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

	private class Node(val pos: Long, val g: Double, val f: Double)

	fun plan(request: HideonleafPlanRequest, cells: HideonleafCells): HideonleafPlan {
		val startedAt = System.nanoTime()
		val deadline = startedAt + request.budgetMs * 1_000_000L
		val goal = request.goal
		val goalCell = if (goal.kind == HideonleafGoal.Kind.ETHER_ONTO) {
			HideonleafRays.etherwarpLanding(cells, BlockPos.asLong(goal.x, goal.y, goal.z))
		} else {
			HideonleafRays.NONE
		}
		val open = PriorityQueue<Node>(256, compareBy { it.f })
		val gScore = Long2DoubleOpenHashMap().apply { defaultReturnValue(Double.MAX_VALUE) }
		val parentCell = Long2LongOpenHashMap()
		val parentStep = Long2ObjectOpenHashMap<HideonleafStep>()
		val closed = LongOpenHashSet()
		val landings = LongOpenHashSet()

		gScore.put(request.start, 0.0)
		open.add(Node(request.start, 0.0, heuristic(goal, goalCell, request.start)))
		var bestCell = request.start
		var bestH = heuristic(goal, goalCell, request.start)
		var expanded = 0
		var reached = HideonleafRays.NONE

		fun relax(from: Long, g: Double, step: HideonleafStep, cost: Double) {
			val to = step.to
			if (closed.contains(to)) return
			val candidate = g + cost
			if (candidate >= gScore.get(to)) return
			gScore.put(to, candidate)
			parentCell.put(to, from)
			parentStep.put(to, step)
			open.add(Node(to, candidate, candidate + heuristic(goal, goalCell, to)))
		}

		while (open.isNotEmpty()) {
			if ((expanded and 15) == 0 && (System.nanoTime() > deadline || request.cancelled.get())) break
			if (expanded >= MAX_EXPANSIONS) break
			val node = open.poll()
			if (!closed.add(node.pos)) continue
			if (node.g > gScore.get(node.pos)) continue
			expanded++
			if (isGoal(goal, goalCell, node.pos)) {
				reached = node.pos
				break
			}
			val h = heuristic(goal, goalCell, node.pos)
			if (h < bestH) {
				bestH = h
				bestCell = node.pos
			}

			val x = BlockPos.getX(node.pos)
			val y = BlockPos.getY(node.pos)
			val z = BlockPos.getZ(node.pos)
			val isStart = node.pos == request.start
			val originX = if (isStart) request.startX else x + 0.5
			val originY = if (isStart) request.startY else y.toDouble()
			val originZ = if (isStart) request.startZ else z + 0.5
			expandWalk(cells, request, x, y, z) { step, cost -> relax(node.pos, node.g, step, cost) }
			if (request.allowEther) {
				expandEther(cells, request, goalCell, landings, node.pos, originX, originY, originZ) { step, cost -> relax(node.pos, node.g, step, cost) }
			}
			if (request.allowAotv) {
				expandAotv(cells, request, landings, node.pos, originX, originY, originZ) { step, cost -> relax(node.pos, node.g, step, cost) }
			}
		}

		val end = if (reached != HideonleafRays.NONE) reached else bestCell
		val steps = ArrayList<HideonleafStep>()
		var cursor = end
		while (cursor != request.start) {
			val step = parentStep.get(cursor) ?: break
			steps += step
			cursor = parentCell.get(cursor)
		}
		steps.reverse()
		return HideonleafPlan(request.id, steps, reached != HideonleafRays.NONE, expanded, (System.nanoTime() - startedAt) / 1_000_000L)
	}

	private inline fun expandWalk(cells: HideonleafCells, request: HideonleafPlanRequest, x: Int, y: Int, z: Int, edge: (HideonleafStep, Double) -> Unit) {
		val blocked = request.blocked
		for (direction in DIRECTIONS) {
			val nx = x + direction[0]
			val nz = z + direction[1]
			val diagonal = direction[0] != 0 && direction[1] != 0
			val length = if (diagonal) DIAGONAL else 1.0
			if (diagonal && (!isOpen(cells, blocked, x + direction[0], y, z) || !isOpen(cells, blocked, x, y, z + direction[1]))) continue
			if (standable(cells, blocked, nx, y, nz)) {
				edge(HideonleafStep(HideonleafStepKind.WALK, BlockPos.asLong(nx, y, nz)), walkCost(cells, nx, y, nz, length, request.walkCostPerBlock))
				continue
			}
			if (isOpen(cells, blocked, nx, y, nz)) {
				// Walk off the edge and drop up to MAX_DROP blocks.
				var drop = 1
				while (drop <= MAX_DROP) {
					val feet = cells.flags(nx, y - drop, nz)
					if (feet and UNKNOWN != 0 || feet and PASSABLE == 0 || blocked.contains(BlockPos.asLong(nx, y - drop, nz))) break
					if (standable(cells, blocked, nx, y - drop, nz)) {
						edge(HideonleafStep(HideonleafStepKind.WALK, BlockPos.asLong(nx, y - drop, nz)), walkCost(cells, nx, y, nz, length, request.walkCostPerBlock) + drop * DROP_COST)
						break
					}
					drop++
				}
				continue
			}
			// Jump up one block, orthogonal only, with head room above the start.
			if (!diagonal && standable(cells, blocked, nx, y + 1, nz) && cells.flags(x, y + 2, z) and PASSABLE != 0) {
				edge(HideonleafStep(HideonleafStepKind.WALK, BlockPos.asLong(nx, y + 1, nz)), walkCost(cells, nx, y, nz, length, request.walkCostPerBlock) + JUMP_COST)
			}
		}
	}

	private inline fun expandEther(
		cells: HideonleafCells,
		request: HideonleafPlanRequest,
		goalCell: Long,
		landings: LongOpenHashSet,
		self: Long,
		originX: Double,
		originY: Double,
		originZ: Double,
		edge: (HideonleafStep, Double) -> Unit,
	) {
		val eyeX = originX
		val eyeY = originY + HideonleafRays.SNEAK_EYE_HEIGHT
		val eyeZ = originZ
		val goal = request.goal
		val range = request.etherRange
		if (goal.kind == HideonleafGoal.Kind.ETHER_ONTO) {
			val target = BlockPos.asLong(goal.x, goal.y, goal.z)
			val aim = HideonleafRays.aimAt(cells, eyeX, eyeY, eyeZ, target, range)
			if (aim != null) {
				edge(HideonleafStep(HideonleafStepKind.ETHER, goalCell, target, aim[0], aim[1]), request.etherwarpCost)
			}
		}
		val goalDx = goal.x + 0.5 - eyeX
		val goalDz = goal.z + 0.5 - eyeZ
		val goalHorizontal = sqrt(goalDx * goalDx + goalDz * goalDz)
		val prune = goalHorizontal > PRUNE_MIN_DISTANCE
		val gx = if (goalHorizontal > 1.0E-6) goalDx / goalHorizontal else 0.0
		val gz = if (goalHorizontal > 1.0E-6) goalDz / goalHorizontal else 0.0
		landings.clear()
		for (ray in HideonleafRays.FAN) {
			if (prune && kotlin.math.abs(ray.pitch) < PRUNE_MAX_PITCH && ray.hx * gx + ray.hz * gz < PRUNE_MIN_DOT) continue
			val target = HideonleafRays.etherwarpTarget(cells, eyeX, eyeY, eyeZ, ray.dx, ray.dy, ray.dz, range)
			if (target == HideonleafRays.NONE) continue
			val landing = HideonleafRays.etherwarpLanding(cells, target)
			if (landing == self || !landings.add(landing)) continue
			if (landing != goalCell && (request.blocked.contains(landing) || request.blocked.contains(BlockPos.offset(landing, 0, 1, 0)))) continue
			val distance = distance(self, landing)
			edge(HideonleafStep(HideonleafStepKind.ETHER, landing, target, ray.yaw, ray.pitch), request.etherwarpCost + distance * ETHER_DISTANCE_COST)
		}
	}

	private inline fun expandAotv(
		cells: HideonleafCells,
		request: HideonleafPlanRequest,
		landings: LongOpenHashSet,
		self: Long,
		originX: Double,
		originY: Double,
		originZ: Double,
		edge: (HideonleafStep, Double) -> Unit,
	) {
		val goal = request.goal
		val goalDx = goal.x + 0.5 - originX
		val goalDz = goal.z + 0.5 - originZ
		val goalHorizontal = sqrt(goalDx * goalDx + goalDz * goalDz)
		val prune = goalHorizontal > PRUNE_MIN_DISTANCE
		val gx = if (goalHorizontal > 1.0E-6) goalDx / goalHorizontal else 0.0
		val gz = if (goalHorizontal > 1.0E-6) goalDz / goalHorizontal else 0.0
		landings.clear()
		for (ray in AOTV_FAN) {
			if (prune && kotlin.math.abs(ray.pitch) < PRUNE_MAX_PITCH && ray.hx * gx + ray.hz * gz < PRUNE_MIN_DOT) continue
			val landing = HideonleafAotv.predict(
				cells, originX, originY, originZ, HideonleafRays.STAND_EYE_HEIGHT, ray.dx, ray.dy, ray.dz, request.aotvRange,
			) ?: continue
			val lx = kotlin.math.floor(landing[0]).toInt()
			val lz = kotlin.math.floor(landing[2]).toInt()
			val ly = HideonleafRays.settle(cells, lx, kotlin.math.floor(landing[1]).toInt(), lz) ?: continue
			val cell = BlockPos.asLong(lx, ly, lz)
			if (cell == self || !landings.add(cell)) continue
			if (request.blocked.contains(cell) || request.blocked.contains(BlockPos.offset(cell, 0, 1, 0))) continue
			edge(HideonleafStep(HideonleafStepKind.AOTV, cell, HideonleafRays.NONE, ray.yaw, ray.pitch, landing), request.transmissionCost)
		}
	}

	private fun isOpen(cells: HideonleafCells, blocked: LongOpenHashSet, x: Int, y: Int, z: Int): Boolean {
		val feet = cells.flags(x, y, z)
		val head = cells.flags(x, y + 1, z)
		if ((feet or head) and UNKNOWN != 0) return false
		if (feet and PASSABLE == 0 || head and PASSABLE == 0) return false
		return !blocked.contains(BlockPos.asLong(x, y, z)) && !blocked.contains(BlockPos.asLong(x, y + 1, z))
	}

	private fun standable(cells: HideonleafCells, blocked: LongOpenHashSet, x: Int, y: Int, z: Int): Boolean =
		HideonleafRays.isStandable(cells, x, y, z) &&
			!blocked.contains(BlockPos.asLong(x, y, z)) &&
			!blocked.contains(BlockPos.asLong(x, y + 1, z))

	private fun walkCost(cells: HideonleafCells, x: Int, y: Int, z: Int, length: Double, perBlock: Double): Double {
		val water = cells.flags(x, y, z) and WATER != 0
		return length * perBlock * if (water) WATER_FACTOR else 1.0
	}

	private fun isGoal(goal: HideonleafGoal, goalCell: Long, cell: Long): Boolean = when (goal.kind) {
		HideonleafGoal.Kind.ETHER_ONTO -> cell == goalCell
		HideonleafGoal.Kind.NEAR -> distanceTo(goal, cell, horizontal = false) <= goal.radius
		HideonleafGoal.Kind.NEAR_COLUMN -> distanceTo(goal, cell, horizontal = true) <= goal.radius
	}

	private fun heuristic(goal: HideonleafGoal, goalCell: Long, cell: Long): Double {
		val remaining = when (goal.kind) {
			HideonleafGoal.Kind.ETHER_ONTO -> distance(cell, goalCell)
			HideonleafGoal.Kind.NEAR -> (distanceTo(goal, cell, horizontal = false) - goal.radius).coerceAtLeast(0.0)
			HideonleafGoal.Kind.NEAR_COLUMN -> (distanceTo(goal, cell, horizontal = true) - goal.radius).coerceAtLeast(0.0)
		}
		return remaining * HEURISTIC_PER_BLOCK
	}

	private fun distanceTo(goal: HideonleafGoal, cell: Long, horizontal: Boolean): Double {
		val dx = (BlockPos.getX(cell) - goal.x).toDouble()
		val dy = if (horizontal) 0.0 else (BlockPos.getY(cell) - goal.y).toDouble()
		val dz = (BlockPos.getZ(cell) - goal.z).toDouble()
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	private fun distance(a: Long, b: Long): Double {
		val dx = (BlockPos.getX(a) - BlockPos.getX(b)).toDouble()
		val dy = (BlockPos.getY(a) - BlockPos.getY(b)).toDouble()
		val dz = (BlockPos.getZ(a) - BlockPos.getZ(b)).toDouble()
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	private const val WATER_FACTOR = 3.0
	private const val JUMP_COST = 1.0
	private const val DROP_COST = 0.3
	private const val ETHER_DISTANCE_COST = 0.005
	private const val HEURISTIC_PER_BLOCK = 0.15
	private const val DIAGONAL = 1.4142135623730951
	private const val MAX_DROP = 3
	private const val MAX_EXPANSIONS = 60_000
	private const val PRUNE_MIN_DISTANCE = 10.0
	private const val PRUNE_MAX_PITCH = 65.0f
	private const val PRUNE_MIN_DOT = 0.17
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
