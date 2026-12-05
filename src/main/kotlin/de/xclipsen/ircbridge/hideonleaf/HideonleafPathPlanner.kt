package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.CLEARANCE_BLOCK
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.ETHER_PASS
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.NO_TARGET
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.PASSABLE
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.SUPPORT
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.UNKNOWN
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.WATER
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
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
import kotlin.math.asin
import kotlin.math.atan2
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

		/**
		 * Cheapest ticks per block of straight-line progress over all allowed edges: walking (or dropping) per block,
		 * or a full teleport hop divided by its farthest feet-to-feet reach. Linear, so every hop towards the goal
		 * lowers h; a step-shaped hop-count bound would be tighter but flat within a hop ring, which turns A* into
		 * Dijkstra across every teleport landing.
		 */
		private val minRate: Double = run {
			var rate = min(request.walkTicksPerBlock, DROP_TICKS)
			if (request.allowEther) rate = min(rate, request.etherwarpCost / (request.etherRange + ETHER_REACH_SLACK))
			if (request.allowAotv) rate = min(rate, request.transmissionCost / (request.aotvRange + AOTV_REACH_SLACK))
			rate
		}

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

		/** Blocks walked since the last node that cast teleport fans; see [FAN_WALK_SPACING]. */
		private var walked = FloatArray(INITIAL_NODES)

		private var heapSize = 0
		private var heapNode = IntArray(INITIAL_NODES)
		private var heapF = DoubleArray(INITIAL_NODES)
		private var heapG = DoubleArray(INITIAL_NODES)

		private val landings = LongOpenHashSet()

		/** Etherwarp target block -> safe landing cell or [HideonleafRays.NONE]; many rays from many nodes share targets. */
		private val landingCache = Long2LongOpenHashMap().apply { defaultReturnValue(UNCHECKED) }
		private var best = 0
		private var goalNode = -1
		private var expanded = 0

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
			// A cell one or two walked blocks from a fanned cell sees nearly the same landings: walk on instead.
			val fans = isStart || kind[node] != WALK_KIND || walked[node] >= FAN_WALK_SPACING
			if (fans) walked[node] = 0.0f
			expandWalk(node, x, y, z)
			// The goal check stays on every node: one block can decide whether the goal block is visible.
			if (etherOnto && request.allowEther && !isStart) tryGoalShot(node, originX, originY, originZ)
			if (!fans) return
			if (request.allowEther) {
				landings.clear()
				expandEtherFan(node, originX, originY, originZ)
				expandEtherDirected(node, originX, originY, originZ)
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
				if (hit != HideonleafRays.NONE) etherEdge(node, hit, ray.yaw, ray.pitch, originX, eyeY, originZ)
			}
		}

		/**
		 * Extra etherwarp rays at standable surface tops along and beside the goal direction, out to the full range.
		 * The uniform fan is 6–7° apart, which leaves gaps of several blocks at long range, exactly where long hops
		 * land. Per column the highest surface and the one closest to the start-to-goal height line are tried.
		 */
		private fun expandEtherDirected(node: Int, originX: Double, originY: Double, originZ: Double) {
			val eyeY = originY + HideonleafRays.SNEAK_EYE_HEIGHT
			val toGoalX = goalCenterX - originX
			val toGoalZ = goalCenterZ - originZ
			val horizontal = sqrt(toGoalX * toGoalX + toGoalZ * toGoalZ)
			if (horizontal < DIRECTED_MIN_DISTANCE) return
			val ux = toGoalX / horizontal
			val uz = toGoalZ / horizontal
			val reach = min(request.etherRange - 1.0, horizontal + DIRECTED_OVERSHOOT)
			val goalFeetY = if (etherOnto) goal.y + 1.0 else goal.y.toDouble()
			for (fraction in DIRECTED_FRACTIONS) {
				val along = reach * fraction
				if (along < DIRECTED_MIN_DISTANCE) continue
				val lineFeetY = originY + (goalFeetY - originY) * min(1.0, along / horizontal)
				for (lateral in DIRECTED_LATERALS) {
					val side = along * lateral
					val columnX = floor(originX + ux * along - uz * side).toInt()
					val columnZ = floor(originZ + uz * along + ux * side).toInt()
					directedColumn(node, originX, eyeY, originZ, columnX, columnZ, lineFeetY)
				}
			}
		}

		private fun directedColumn(node: Int, originX: Double, eyeY: Double, originZ: Double, columnX: Int, columnZ: Int, lineFeetY: Double) {
			val top = floor(max(eyeY, lineFeetY)).toInt() + DIRECTED_SCAN_UP
			val bottom = floor(min(eyeY, lineFeetY)).toInt() - DIRECTED_SCAN_DOWN
			var highest = Int.MIN_VALUE
			var nearest = Int.MIN_VALUE
			var nearestGap = Double.MAX_VALUE
			var above = cells.flags(columnX, top + 1, columnZ)
			var aboveTwo = cells.flags(columnX, top + 2, columnZ)
			var y = top
			while (y >= bottom) {
				val flags = cells.flags(columnX, y, columnZ)
				if (isSurface(flags, above, aboveTwo)) {
					if (highest == Int.MIN_VALUE) highest = y
					val gap = abs(y + 1 - lineFeetY)
					if (gap < nearestGap) {
						nearestGap = gap
						nearest = y
					}
				}
				aboveTwo = above
				above = flags
				y--
			}
			if (highest != Int.MIN_VALUE) directedRay(node, originX, eyeY, originZ, columnX, highest, columnZ)
			if (nearest != Int.MIN_VALUE && nearest != highest) directedRay(node, originX, eyeY, originZ, columnX, nearest, columnZ)
		}

		/** A solid, targetable top with two free, dry landing cells above: what an etherwarp can stand on. */
		private fun isSurface(flags: Int, above: Int, aboveTwo: Int): Boolean =
			(flags or above or aboveTwo) and UNKNOWN == 0 &&
				flags and ETHER_PASS == 0 && flags and SUPPORT != 0 && flags and NO_TARGET == 0 &&
				above and PASSABLE != 0 && aboveTwo and PASSABLE != 0 &&
				(above or aboveTwo) and CLEARANCE_BLOCK == 0 && (above or aboveTwo) and WATER == 0

		/** Casts one ray at the top-face centre (aimAt's first point); whatever it really hits becomes the edge. */
		private fun directedRay(node: Int, originX: Double, eyeY: Double, originZ: Double, x: Int, y: Int, z: Int) {
			val dx = x + 0.5 - originX
			val dy = y + TOP_FACE - eyeY
			val dz = z + 0.5 - originZ
			val length = sqrt(dx * dx + dy * dy + dz * dz)
			if (length < 1.0E-6 || length > request.etherRange) return
			val hit = HideonleafRays.etherwarpTarget(cells, originX, eyeY, originZ, dx / length, dy / length, dz / length, request.etherRange)
			if (hit == HideonleafRays.NONE) return
			val rayYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
			val rayPitch = Math.toDegrees(-asin(dy / length)).toFloat()
			etherEdge(node, hit, rayYaw, rayPitch, originX, eyeY, originZ)
		}

		private fun etherEdge(node: Int, hit: Long, rayYaw: Float, rayPitch: Float, originX: Double, eyeY: Double, originZ: Double) {
			// The goal block is only taken through tryGoalShot, whose aim the bot can reproduce.
			if (hit == goalTarget) return
			val cell = safeLanding(hit)
			if (cell == HideonleafRays.NONE || cell == pos[node] || !landings.add(cell)) return
			var edgeYaw = rayYaw
			var edgePitch = rayPitch
			if (node == 0) {
				// The bot executes the first step from exactly here and re-aims with aimAt: keep only targets it can hit.
				val aim = HideonleafRays.aimAt(cells, originX, eyeY, originZ, hit, request.etherRange) ?: return
				edgeYaw = aim[0]
				edgePitch = aim[1]
			}
			val cost = request.etherwarpCost + distance(pos[node], cell) * ETHER_DISTANCE_TICKS
			relax(node, cell, cost, HideonleafStepKind.ETHER, hit, edgeYaw, edgePitch, null)
		}

		/**
		 * Landing cell of an etherwarp onto [hit], or NONE when the bot would not stand there safely: no support (tall
		 * blocks drop the player), water at feet or head (swimming stalls the next aim), shulkers, or the goal cell.
		 */
		private fun safeLanding(hit: Long): Long {
			val cached = landingCache.get(hit)
			if (cached != UNCHECKED) return cached
			val cell = HideonleafRays.etherwarpLanding(cells, hit)
			val x = BlockPos.getX(cell)
			val y = BlockPos.getY(cell)
			val z = BlockPos.getZ(cell)
			val safe = cell != goalCell && standable(x, y, z) && dry(x, y, z)
			val result = if (safe) cell else HideonleafRays.NONE
			landingCache.put(hit, result)
			return result
		}

		private fun dry(x: Int, y: Int, z: Int): Boolean = (cells.flags(x, y, z) or cells.flags(x, y + 1, z)) and WATER == 0

		/**
		 * Instant transmission edges. The landing must settle within [MAX_TELEPORT_FALL] blocks and stay dry; the fall
		 * is charged like a walking drop. Far from the goal only rays within ±60° of it are cast: the predictor is
		 * the most expensive part of an expansion and sideways hops rarely help there.
		 */
		private fun expandAotv(node: Int, originX: Double, originY: Double, originZ: Double) {
			val goalDx = goalCenterX - originX
			val goalDz = goalCenterZ - originZ
			val goalHorizontal = sqrt(goalDx * goalDx + goalDz * goalDz)
			val prune = goalHorizontal > PRUNE_MIN_DISTANCE
			val minDot = if (goalHorizontal > AOTV_TIGHT_PRUNE_RANGES * request.aotvRange) AOTV_TIGHT_PRUNE_DOT else PRUNE_MIN_DOT
			val gx = if (goalHorizontal > 1.0E-6) goalDx / goalHorizontal else 0.0
			val gz = if (goalHorizontal > 1.0E-6) goalDz / goalHorizontal else 0.0
			for (i in AOTV_FAN.indices) {
				val ray = AOTV_FAN[i]
				if (prune && abs(ray.pitch) < PRUNE_MAX_PITCH && ray.hx * gx + ray.hz * gz < minDot) continue
				val predicted = HideonleafAotv.predict(
					cells, originX, originY, originZ, HideonleafRays.STAND_EYE_HEIGHT, ray.dx, ray.dy, ray.dz, request.aotvRange,
				) ?: continue
				val lx = floor(predicted[0]).toInt()
				val lz = floor(predicted[2]).toInt()
				val fromY = floor(predicted[1]).toInt()
				val ly = HideonleafRays.settle(cells, lx, fromY, lz, MAX_TELEPORT_FALL) ?: continue
				val cell = BlockPos.asLong(lx, ly, lz)
				if (cell == pos[node] || cell == goalCell || !landings.add(cell)) continue
				if (blocked.contains(cell) || blocked.contains(BlockPos.offset(cell, 0, 1, 0)) || !dry(lx, ly, lz)) continue
				val cost = request.transmissionCost + (fromY - ly) * DROP_TICKS
				relax(node, cell, cost, HideonleafStepKind.AOTV, HideonleafRays.NONE, ray.yaw, ray.pitch, predicted)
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
			walked[node] = if (stepKind == HideonleafStepKind.WALK) walked[from] + distance(pos[from], to).toFloat() else 0.0f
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
			walked[node] = 0.0f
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
			walked = walked.copyOf(size)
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
		 * start up to range + [GOAL_REACH_SLACK] from the goal block; the rest costs at least [minRate] per block.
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

		private fun bound(remaining: Double): Double = if (remaining <= 0.0) 0.0 else remaining * minRate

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
	 * Inflation of the admissible heuristic: plans cost at most 2× the optimum, but the search heads for the goal
	 * instead of proving optimality across every teleport-reachable node, which the budget cannot afford. The
	 * straight-line bound assumes every hop reaches its full range, so the inflated value is still rarely above
	 * the real remaining cost in a jungle.
	 */
	private const val HEURISTIC_WEIGHT = 2.0

	/** Walked blocks between cells that cast teleport fans; cells in between only get walk and goal-shot edges. */
	private const val FAN_WALK_SPACING = 3.0f
	private val WALK_KIND = HideonleafStepKind.WALK.ordinal.toByte()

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
	/** Falling takes about 5 ticks for one block and 9 for three. */
	private const val DROP_TICKS = 3.0
	private const val ETHER_DISTANCE_TICKS = 0.01
	private const val DIAGONAL = 1.4142135623730951
	private const val MAX_DROP = 3
	private const val MAX_EXPANSIONS = 20_000
	private const val MAX_NODES = 400_000
	private const val INITIAL_NODES = 4096
	private const val PRUNE_MIN_DISTANCE = 10.0
	private const val PRUNE_MAX_PITCH = 65.0f
	private const val PRUNE_MIN_DOT = 0.17

	/** Instant transmissions are cast only within ±60° of the goal once it is this many ranges away. */
	private const val AOTV_TIGHT_PRUNE_RANGES = 2.0
	private const val AOTV_TIGHT_PRUNE_DOT = 0.5

	/** Longest fall accepted after a teleport; deeper drops are slow and often end somewhere unplanned. */
	private const val MAX_TELEPORT_FALL = 3

	/** Landing-cache marker for a target not yet checked; NONE means checked and unsafe. */
	private const val UNCHECKED = Long.MIN_VALUE + 1
	private const val TOP_FACE = 0.999
	private const val DIRECTED_MIN_DISTANCE = 6.0
	private const val DIRECTED_OVERSHOOT = 4.0
	private const val DIRECTED_SCAN_UP = 12
	private const val DIRECTED_SCAN_DOWN = 16
	private val DIRECTED_FRACTIONS = doubleArrayOf(1.0, 0.85, 0.7, 0.55, 0.4, 0.25)

	/** Sideways offsets as a fraction of the distance along the goal direction (about ±8.5° and ±17°). */
	private val DIRECTED_LATERALS = doubleArrayOf(0.0, -0.15, 0.15, -0.3, 0.3)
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
