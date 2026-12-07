package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks.CLEARANCE_BLOCK
import de.xclipsen.ircbridge.automation.WarpBlocks.ETHER_PASS
import de.xclipsen.ircbridge.automation.WarpBlocks.NO_TARGET
import de.xclipsen.ircbridge.automation.WarpBlocks.PASSABLE
import de.xclipsen.ircbridge.automation.WarpBlocks.SUPPORT
import de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN
import de.xclipsen.ircbridge.automation.WarpBlocks.WATER
import it.unimi.dsi.fastutil.HashCommon
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap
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
	val target: Long = EtherwarpRays.NONE,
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
	/**
	 * Teleport edges (see [HideonleafPathPlanner.edgeKey]: from-cell and etherwarp target or transmission landing cell)
	 * whose fresh prediction failed repeatedly in the bot; the planner never offers them again while banned.
	 */
	val bannedEdges: LongOpenHashSet = LongOpenHashSet(),
	val etherwarpManaCost: Int = 90,
	val transmissionManaCost: Int = 45,
	val budgetMs: Long = DEFAULT_BUDGET_MS,
	/** Mana shown on the action bar when the plan was requested, or -1 when unknown (then mana keeps its flat price). */
	val mana: Int = -1,
	val maxMana: Int = -1,
	/** Estimated mana regenerated per client tick (see [HideonleafItems.manaRegenPerTick]). */
	val manaRegenPerTick: Double = 1.0,
	/** Mana kept back for the escape after the entry: spending into it is priced like waiting for it. */
	val manaReserve: Int = 0,
	/** Seed of this search's small route noise and transmission fan phase, so equal routes do not repeat exactly. */
	val routeSeed: Long = kotlin.random.Random.nextLong(),
	/**
	 * The macro's variation (0..1) when the plan was requested: raises the route noise above its fixed share (see
	 * [HideonleafVariation.routeNoiseShare]). Read on the client thread and carried here, like [routeSeed].
	 */
	val routeVariation: Double = 0.0,
	/**
	 * Inflation of the heuristic for this search; above [DEFAULT_HEURISTIC_WEIGHT] the search is greedier (cheaper,
	 * less optimal), which suits goals that only need to be approached roughly, like a scouting vantage.
	 */
	val heuristicWeight: Double = DEFAULT_HEURISTIC_WEIGHT,
) {
	/**
	 * All planner costs are client ticks of wall-clock time. A teleport hop is the bot's aim, settle and click
	 * (6–10 ticks), the post-teleport settle and the replan that follows every hop, plus a small mana surcharge so
	 * a single instant transmission still beats an etherwarp when it is enough. These are the flat costs (also the
	 * heuristic's lower bound); the search adds [manaPrice]'s rise above [MANA_TICKS] per edge as mana runs low.
	 */
	val etherwarpCost: Double = ETHER_BASE_TICKS + etherwarpManaCost * MANA_TICKS
	val transmissionCost: Double = AOTV_BASE_TICKS + transmissionManaCost * MANA_TICKS

	/** Ticks per walked block: the bot's Speed clamp 0.5 maps to about 0.28 blocks per tick in rough terrain. */
	val walkTicksPerBlock: Double = walkCostPerBlock * WALK_TICKS_PER_COST

	val cancelled = AtomicBoolean(false)

	/** Whether mana is known, so its price rises as it runs low (see [manaPrice]). */
	val manaAware: Boolean
		get() = mana >= 0 && manaRegenPerTick > 0.0

	/** Mana left above [manaReserve] before anything is spent; NaN when mana is unknown. */
	val manaHeadroom: Double
		get() = if (manaAware) (mana - manaReserve).toDouble() else Double.NaN

	/**
	 * Ticks per mana point with [remaining] mana left above the reserve. The flat [MANA_TICKS] while at least
	 * [MANA_SOFT_FRACTION] of the maximum is left, then rising quadratically to the real wait time (1 / regen) at the
	 * reserve, and that wait time below it: every hop is priced by how close it brings the bot to a mana wait, so
	 * cheaper routes (instant transmission) win before the bot has to stop, not after.
	 */
	fun manaPrice(remaining: Double): Double {
		if (!manaAware) return MANA_TICKS
		val wait = max(MANA_TICKS, 1.0 / manaRegenPerTick)
		if (remaining <= 0.0) return wait
		val soft = MANA_SOFT_FRACTION * (if (maxMana > 0) maxMana else mana).coerceAtLeast(1)
		if (remaining >= soft) return MANA_TICKS
		val fraction = (soft - remaining) / soft
		return MANA_TICKS + (wait - MANA_TICKS) * fraction * fraction
	}

	companion object {
		const val DEFAULT_BUDGET_MS = 400L
		const val DEFAULT_HEURISTIC_WEIGHT = 2.0

		private const val ETHER_BASE_TICKS = 15.0
		private const val AOTV_BASE_TICKS = 13.0
		const val MANA_TICKS = 0.04

		/** Mana price starts rising once less than this share of the maximum is left above the reserve. */
		private const val MANA_SOFT_FRACTION = 0.5
		private const val WALK_TICKS_PER_COST = 1.0 / 0.14
	}
}

internal class HideonleafPlan(
	val id: Long,
	val steps: List<HideonleafStep>,
	val complete: Boolean,
	val expanded: Int,
	val millis: Long,
	/** Debug: verified goal vantage cells, their search time and how the end node was chosen. */
	val vantages: Int = 0,
	val vantageMs: Long = 0L,
	val note: String = "",
	/** Mana the steps spend and the ticks the rising mana price added on top of the flat price (debug). */
	val manaSpent: Int = 0,
	val manaSurchargeTicks: Double = 0.0,
	/**
	 * Planned cost of the steps in ticks (g of the end node, mana surcharge included, without the variation's share of
	 * the route noise, which is no travel time); 0 for an empty plan.
	 */
	val ticks: Double = 0.0,
)

/**
 * Weighted A* over standing cells with walk, etherwarp and instant-transmission edges, run on one bounded background
 * thread against a [HideonleafSnapshotView]. Costs are ticks; the heuristic is a tick lower bound that the search
 * inflates by [HideonleafPlanRequest.heuristicWeight] (default [HEURISTIC_WEIGHT]). Every node uses its real standing height ([HideonleafRays.feetY]), so a slab cell
 * casts its rays from half a block lower exactly like the bot does.
 *
 * For an etherwarp goal the search first collects vantage cells: standable cells whose sneaking eye has a verified
 * etherwarp aim at the goal block (found by marching rays backwards from its top face). The heuristic then leads to
 * the nearest vantage, and every fanned node casts a directed ray at each vantage's ground block. Returns the partial
 * path to the node with the least remaining heuristic (or, failing that, the one nearest the goal) when the budget
 * runs out.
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

	/** Identity of a teleport edge: the from-cell and the etherwarp target block (or the transmission landing cell). */
	fun edgeKey(from: Long, to: Long): Long = HashCommon.mix(from) * 31L + HashCommon.mix(to)

	fun plan(request: HideonleafPlanRequest, cells: WarpCells): HideonleafPlan {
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
	private class Search(private val request: HideonleafPlanRequest, private val cells: WarpCells, private val startedAt: Long) {
		private val goal = request.goal
		private val blocked = request.blocked
		private val etherOnto = goal.kind == HideonleafGoal.Kind.ETHER_ONTO
		private val goalTarget = if (etherOnto) BlockPos.asLong(goal.x, goal.y, goal.z) else EtherwarpRays.NONE
		private val goalCell = if (etherOnto) EtherwarpRays.etherwarpLanding(cells, goalTarget) else EtherwarpRays.NONE
		private val goalCenterX = goal.x + 0.5
		private val goalCenterZ = goal.z + 0.5
		private val banned = request.bannedEdges
		private val weight = request.heuristicWeight
		/** Route noise share of this search ([routeNoise]) and the part of it the variation adds. */
		private val noiseShare = HideonleafVariation.routeNoiseShare(request.routeVariation)
		private val variationNoiseShare = HideonleafVariation.variationNoiseShare(request.routeVariation)

		/** Verified vantage cells (packed) and their feet positions; see [findVantages]. */
		private var vantageCells = LongArray(0)
		private var vantageX = DoubleArray(0)
		private var vantageY = DoubleArray(0)
		private var vantageZ = DoubleArray(0)
		private var vantageMs = 0L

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

		/** Mana spent on the way to the node and the mana surcharge ticks included in its g. */
		private var spent = IntArray(INITIAL_NODES)
		private var surcharge = FloatArray(INITIAL_NODES)

		/**
		 * This search's instant-transmission fan: the shared layout turned by a random yaw phase and nudged in pitch, so
		 * planned transmission aims are not the same 22.5° grid angles every time.
		 */
		private val aotvFan: List<HideonleafRays.FanRay> = run {
			val random = java.util.Random(request.routeSeed)
			buildAotvFan(random.nextFloat() * AOTV_FAN_YAW_STEP, (random.nextFloat() - 0.5f) * 2.0f * AOTV_FAN_PITCH_JITTER, random)
		}

		/** Blocks walked since the last node that cast teleport fans; see [FAN_WALK_SPACING]. */
		private var walked = FloatArray(INITIAL_NODES)

		private var heapSize = 0
		private var heapNode = IntArray(INITIAL_NODES)
		private var heapF = DoubleArray(INITIAL_NODES)
		private var heapG = DoubleArray(INITIAL_NODES)

		private val landings = LongOpenHashSet()

		/** Etherwarp target block -> safe landing cell or [EtherwarpRays.NONE]; many rays from many nodes share targets. */
		private val landingCache = Long2LongOpenHashMap().apply { defaultReturnValue(UNCHECKED) }
		private var best = 0
		private var closest = 0
		private var goalNode = -1
		private var expanded = 0
		private var note = ""

		fun run(): HideonleafPlan {
			// A direct shot from the exact start eye needs no search at all.
			if (etherOnto && request.allowEther && !isBanned(request.start, goalTarget)) {
				val aim = EtherwarpRays.aimAt(
					cells, request.startX, request.startY + EtherwarpRays.SNEAK_EYE_HEIGHT, request.startZ, goalTarget, request.etherRange,
				)
				if (aim != null) {
					note = "direct"
					return finish(
						listOf(HideonleafStep(HideonleafStepKind.ETHER, goalCell, goalTarget, aim[0], aim[1])), true, request.etherwarpManaCost, 0.0,
						request.etherwarpCost,
					)
				}
			}
			if (etherOnto && request.allowEther) findVantages()

			val deadline = startedAt + request.budgetMs * 1_000_000L
			val start = addNode(request.start)
			g[start] = 0.0
			parent[start] = -1
			push(start, weight * h[start], 0.0)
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

			// A generated goal is a valid (if not proven best) complete path; otherwise use the best progress, and when
			// even that is the start, the node nearest the goal: a partial plan must always move somewhere useful.
			val end = when {
				reached >= 0 -> reached.also { note = "goal" }
				goalNode >= 0 -> goalNode.also { note = "goal(unproven)" }
				best != 0 -> best.also { note = "best-h" }
				closest != 0 && goalDistance(pos[closest]) < goalDistance(pos[0]) - MIN_PARTIAL_GAIN -> closest.also { note = "nearest" }
				else -> 0.also { note = "none" }
			}
			val steps = reconstruct(end)
			return finish(steps, end == goalNode, spent[end], surcharge[end].toDouble(), g[end] - variationNoise(steps))
		}

		private fun finish(steps: List<HideonleafStep>, complete: Boolean, manaSpent: Int, manaSurcharge: Double, ticks: Double): HideonleafPlan =
			HideonleafPlan(
				request.id, steps, complete, expanded, (System.nanoTime() - startedAt) / 1_000_000L, vantageCells.size, vantageMs, note,
				manaSpent, manaSurcharge, ticks,
			)

		/**
		 * Extra ticks for spending [manaCost] after [node] on top of the flat price already in the base edge cost: the
		 * price at the midpoint of the spend, with what is left counted after the mana the path spent so far and the
		 * regeneration during its ticks.
		 */
		private fun manaSurcharge(node: Int, manaCost: Int): Double {
			if (!request.manaAware) return 0.0
			val remaining = request.manaHeadroom - spent[node] + request.manaRegenPerTick * g[node] - manaCost * 0.5
			return manaCost * (request.manaPrice(remaining) - HideonleafPlanRequest.MANA_TICKS)
		}

		/**
		 * Small positive per-landing noise on teleport base costs: near-equal routes alternate between searches, more so
		 * with the macro's variation ([HideonleafVariation.routeNoise], deterministic per search seed and landing cell).
		 */
		private fun routeNoise(cell: Long, base: Double): Double = HideonleafVariation.routeNoise(cell, request.routeSeed, base, noiseShare)

		/** Ticks the variation's share of [routeNoise] added along [steps]: no travel time, so the plan's cost leaves it out. */
		private fun variationNoise(steps: List<HideonleafStep>): Double {
			if (variationNoiseShare == 0.0) return 0.0
			var total = 0.0
			for (step in steps) {
				// Every transmission and every etherwarp except the goal shot carries the noise of its landing cell.
				val base = when {
					step.kind == HideonleafStepKind.AOTV -> request.transmissionCost
					step.kind == HideonleafStepKind.ETHER && step.target != goalTarget -> request.etherwarpCost
					else -> continue
				}
				total += HideonleafVariation.routeNoise(step.to, request.routeSeed, base, variationNoiseShare)
			}
			return total
		}

		private fun isBanned(from: Long, to: Long): Boolean = !banned.isEmpty() && banned.contains(edgeKey(from, to))

		/**
		 * Collects up to [MAX_VANTAGES] cells from which an etherwarp onto the goal block is verified with the bot's own
		 * aim: rays are marched backwards from the goal's top face through ray-passable cells; every standable cell whose
		 * sneaking eye sits on such a ray is a candidate, nearest to the start first, verified with [EtherwarpRays.aimAt].
		 */
		private fun findVantages() {
			val began = System.nanoTime()
			val goalInfo = cells.info(goal.x, goal.y, goal.z)
			val originX = goalCenterX
			val originY = goal.y + (if (goalInfo.top > 0.0) min(goalInfo.top, 1.0) else 1.0) + 1.0E-3
			val originZ = goalCenterZ
			val maxLength = request.etherRange - 1.0
			val seen = LongOpenHashSet()
			val candidates = ArrayList<Long>()
			val candidateFeet = Long2DoubleOpenHashMap()
			for (ray in VANTAGE_RAYS) {
				var lastX = Int.MIN_VALUE
				var lastY = Int.MIN_VALUE
				var lastZ = Int.MIN_VALUE
				var t = VANTAGE_MIN_DISTANCE
				while (t <= maxLength) {
					val px = originX + ray[0] * t
					val py = originY + ray[1] * t
					val pz = originZ + ray[2] * t
					t += VANTAGE_STEP
					val bx = floor(px).toInt()
					val by = floor(py).toInt()
					val bz = floor(pz).toInt()
					if (bx == lastX && by == lastY && bz == lastZ) continue
					lastX = bx
					lastY = by
					lastZ = bz
					val flags = cells.flags(bx, by, bz)
					if (flags and UNKNOWN != 0 || flags and ETHER_PASS == 0) break
					// The sneaking eye sits 0.77–1.47 above the feet cell's floor (slab to carpet): two feet cells qualify.
					for (feetCellY in floor(py - 1.47).toInt()..floor(py - 0.77).toInt()) {
						val cell = BlockPos.asLong(bx, feetCellY, bz)
						if (!seen.add(cell) || cell == goalCell || !standable(bx, feetCellY, bz) || !dry(bx, feetCellY, bz)) continue
						if (isBanned(cell, goalTarget)) continue
						candidates += cell
						candidateFeet.put(cell, HideonleafRays.feetY(cells, bx, feetCellY, bz))
					}
				}
				if (candidates.size >= MAX_VANTAGE_CANDIDATES) break
			}
			candidates.sortBy { distance(it, request.start) }
			val accepted = ArrayList<Long>()
			var checks = 0
			for (cell in candidates) {
				if (accepted.size >= MAX_VANTAGES || checks >= MAX_VANTAGE_CHECKS) break
				checks++
				val eyeY = candidateFeet.get(cell) + EtherwarpRays.SNEAK_EYE_HEIGHT
				if (EtherwarpRays.aimAt(cells, BlockPos.getX(cell) + 0.5, eyeY, BlockPos.getZ(cell) + 0.5, goalTarget, request.etherRange) != null) {
					accepted += cell
				}
			}
			vantageCells = accepted.toLongArray()
			vantageX = DoubleArray(accepted.size) { BlockPos.getX(accepted[it]) + 0.5 }
			vantageY = DoubleArray(accepted.size) { candidateFeet.get(accepted[it]) }
			vantageZ = DoubleArray(accepted.size) { BlockPos.getZ(accepted[it]) + 0.5 }
			vantageMs = (System.nanoTime() - began) / 1_000_000L
		}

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
			val originY = if (isStart) request.startY else HideonleafRays.feetY(cells, x, y, z)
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
				expandEtherVantages(node, originX, originY, originZ)
				expandEtherFan(node, originX, originY, originZ, if (isStart) HideonleafRays.FAN else HideonleafRays.COARSE_FAN)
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
			val eyeY = originY + EtherwarpRays.SNEAK_EYE_HEIGHT
			val dx = goalCenterX - originX
			val dy = goal.y + 0.5 - eyeY
			val dz = goalCenterZ - originZ
			val reach = request.etherRange + GOAL_AIM_SLACK
			if (dx * dx + dy * dy + dz * dz > reach * reach) return
			if (isBanned(pos[node], goalTarget)) return
			val aim = EtherwarpRays.aimAt(cells, originX, eyeY, originZ, goalTarget, request.etherRange) ?: return
			val extra = manaSurcharge(node, request.etherwarpManaCost)
			relax(node, goalCell, request.etherwarpCost + extra, HideonleafStepKind.ETHER, goalTarget, aim[0], aim[1], null, request.etherwarpManaCost, extra)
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

		/** One ray at the ground block of every vantage cell in range: the hop that makes the goal shot possible. */
		private fun expandEtherVantages(node: Int, originX: Double, originY: Double, originZ: Double) {
			if (vantageCells.isEmpty()) return
			val eyeY = originY + EtherwarpRays.SNEAK_EYE_HEIGHT
			val reach = request.etherRange + 0.5
			for (i in vantageCells.indices) {
				val cell = vantageCells[i]
				if (cell == pos[node]) continue
				val dx = vantageX[i] - originX
				val dy = vantageY[i] - eyeY
				val dz = vantageZ[i] - originZ
				if (dx * dx + dy * dy + dz * dz > reach * reach) continue
				directedRay(node, originX, eyeY, originZ, BlockPos.getX(cell), BlockPos.getY(cell) - 1, BlockPos.getZ(cell))
			}
		}

		private fun expandEtherFan(node: Int, originX: Double, originY: Double, originZ: Double, fan: List<HideonleafRays.FanRay>) {
			val eyeY = originY + EtherwarpRays.SNEAK_EYE_HEIGHT
			val goalDx = goalCenterX - originX
			val goalDz = goalCenterZ - originZ
			val goalHorizontal = sqrt(goalDx * goalDx + goalDz * goalDz)
			val prune = goalHorizontal > PRUNE_MIN_DISTANCE
			val gx = if (goalHorizontal > 1.0E-6) goalDx / goalHorizontal else 0.0
			val gz = if (goalHorizontal > 1.0E-6) goalDz / goalHorizontal else 0.0
			for (i in fan.indices) {
				val ray = fan[i]
				if (prune && abs(ray.pitch) < PRUNE_MAX_PITCH && ray.hx * gx + ray.hz * gz < PRUNE_MIN_DOT) continue
				val hit = EtherwarpRays.etherwarpTarget(cells, originX, eyeY, originZ, ray.dx, ray.dy, ray.dz, request.etherRange)
				if (hit != EtherwarpRays.NONE) etherEdge(node, hit, ray.yaw, ray.pitch, originX, eyeY, originZ)
			}
		}

		/**
		 * Extra etherwarp rays at standable surface tops along and beside the goal direction, out to the full range.
		 * The uniform fan is 6–7° apart, which leaves gaps of several blocks at long range, exactly where long hops
		 * land. Per column the highest surface and the one closest to the start-to-goal height line are tried.
		 */
		private fun expandEtherDirected(node: Int, originX: Double, originY: Double, originZ: Double) {
			val eyeY = originY + EtherwarpRays.SNEAK_EYE_HEIGHT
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

		/**
		 * Casts one ray at the top-face centre (aimAt's first point) at the block's real collision top, so a slab is
		 * aimed at its surface rather than the air above it; whatever it really hits becomes the edge.
		 */
		private fun directedRay(node: Int, originX: Double, eyeY: Double, originZ: Double, x: Int, y: Int, z: Int) {
			val top = cells.info(x, y, z).top
			val dx = x + 0.5 - originX
			val dy = y + (if (top > 0.0) min(top, 1.0) - (1.0 - TOP_FACE) else TOP_FACE) - eyeY
			val dz = z + 0.5 - originZ
			val length = sqrt(dx * dx + dy * dy + dz * dz)
			if (length < 1.0E-6 || length > request.etherRange) return
			val hit = EtherwarpRays.etherwarpTarget(cells, originX, eyeY, originZ, dx / length, dy / length, dz / length, request.etherRange)
			if (hit == EtherwarpRays.NONE) return
			val rayYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
			val rayPitch = Math.toDegrees(-asin(dy / length)).toFloat()
			etherEdge(node, hit, rayYaw, rayPitch, originX, eyeY, originZ)
		}

		private fun etherEdge(node: Int, hit: Long, rayYaw: Float, rayPitch: Float, originX: Double, eyeY: Double, originZ: Double) {
			// The goal block is only taken through tryGoalShot, whose aim the bot can reproduce.
			if (hit == goalTarget) return
			val cell = safeLanding(hit)
			if (cell == EtherwarpRays.NONE || cell == pos[node] || isBanned(pos[node], hit) || !landings.add(cell)) return
			var edgeYaw = rayYaw
			var edgePitch = rayPitch
			if (node == 0) {
				// The bot executes the first step from exactly here and re-aims with aimAt: keep only targets it can hit.
				val aim = EtherwarpRays.aimAt(cells, originX, eyeY, originZ, hit, request.etherRange) ?: return
				edgeYaw = aim[0]
				edgePitch = aim[1]
			}
			val extra = manaSurcharge(node, request.etherwarpManaCost)
			val cost = request.etherwarpCost + distance(pos[node], cell) * ETHER_DISTANCE_TICKS + routeNoise(cell, request.etherwarpCost) + extra
			relax(node, cell, cost, HideonleafStepKind.ETHER, hit, edgeYaw, edgePitch, null, request.etherwarpManaCost, extra)
		}

		/**
		 * Landing cell of an etherwarp onto [hit], or NONE when the bot would not stand there safely: no support (tall
		 * blocks drop the player), water at feet or head (swimming stalls the next aim), shulkers, or the goal cell.
		 */
		private fun safeLanding(hit: Long): Long {
			val cached = landingCache.get(hit)
			if (cached != UNCHECKED) return cached
			val cell = EtherwarpRays.etherwarpLanding(cells, hit)
			val x = BlockPos.getX(cell)
			val y = BlockPos.getY(cell)
			val z = BlockPos.getZ(cell)
			val safe = cell != goalCell && standable(x, y, z) && dry(x, y, z)
			val result = if (safe) cell else EtherwarpRays.NONE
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
			val extra = manaSurcharge(node, request.transmissionManaCost)
			for (i in aotvFan.indices) {
				val ray = aotvFan[i]
				if (prune && abs(ray.pitch) < PRUNE_MAX_PITCH && ray.hx * gx + ray.hz * gz < minDot) continue
				val predicted = HideonleafAotv.predict(
					cells, originX, originY, originZ, EtherwarpRays.STAND_EYE_HEIGHT, ray.dx, ray.dy, ray.dz, request.aotvRange,
				) ?: continue
				val lx = floor(predicted[0]).toInt()
				val lz = floor(predicted[2]).toInt()
				val fromY = floor(predicted[1]).toInt()
				val ly = HideonleafRays.settle(cells, lx, fromY, lz, MAX_TELEPORT_FALL) ?: continue
				val cell = BlockPos.asLong(lx, ly, lz)
				if (cell == pos[node] || cell == goalCell || isBanned(pos[node], cell) || !landings.add(cell)) continue
				if (blocked.contains(cell) || blocked.contains(BlockPos.offset(cell, 0, 1, 0)) || !dry(lx, ly, lz)) continue
				// A transmission landing is only predicted to about half a block: never beside a void gap (or unknown cells).
				if (HideonleafRays.edgeColumns(cells, lx, ly, lz, AOTV_EDGE_DEPTH, AOTV_VOID_DEPTH) == HideonleafRays.VOID_EDGE) continue
				val cost = request.transmissionCost + (fromY - ly) * DROP_TICKS + routeNoise(cell, request.transmissionCost) + extra
				relax(node, cell, cost, HideonleafStepKind.AOTV, EtherwarpRays.NONE, ray.yaw, ray.pitch, predicted, request.transmissionManaCost, extra)
			}
		}

		private fun relax(
			from: Int,
			to: Long,
			cost: Double,
			stepKind: HideonleafStepKind,
			stepTarget: Long = EtherwarpRays.NONE,
			stepYaw: Float = 0.0f,
			stepPitch: Float = 0.0f,
			stepLanding: DoubleArray? = null,
			stepMana: Int = 0,
			stepSurcharge: Double = 0.0,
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
			spent[node] = spent[from] + stepMana
			surcharge[node] = (surcharge[from] + stepSurcharge).toFloat()
			walked[node] = if (stepKind == HideonleafStepKind.WALK) walked[from] + distance(pos[from], to).toFloat() else 0.0f
			push(node, candidate + weight * h[node], candidate)
			if (isGoalCell(to) && (goalNode < 0 || goalNode == node || candidate < g[goalNode])) goalNode = node
			if (h[node] < h[best] || (h[node] == h[best] && candidate < g[best])) best = node
			if (goalDistance(to) < goalDistance(pos[closest])) closest = node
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
			spent[node] = 0
			surcharge[node] = 0.0f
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
			spent = spent.copyOf(size)
			surcharge = surcharge.copyOf(size)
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
				val remaining = goalDistance(cell)
				// Every cell within etherwarp range of the goal used to get the same h, so a goal hidden from the start
				// turned the search into Dijkstra and the partial plan stayed at the start. With vantages h leads to the
				// nearest one; without, a small distance term still breaks the plateau.
				if (!request.allowEther) {
					bound(remaining)
				} else if (vantageCells.isNotEmpty()) {
					request.etherwarpCost + bound(nearestVantage(cell) - VANTAGE_SLACK) + remaining * TIE_TICKS_PER_BLOCK
				} else {
					request.etherwarpCost + bound(remaining - request.etherRange - GOAL_REACH_SLACK) + remaining * TIE_TICKS_PER_BLOCK
				}
			}
			HideonleafGoal.Kind.NEAR -> bound(distanceTo(cell, horizontal = false) - goal.radius)
			HideonleafGoal.Kind.NEAR_COLUMN -> bound(distanceTo(cell, horizontal = true) - goal.radius)
		}

		private fun bound(remaining: Double): Double = if (remaining <= 0.0) 0.0 else remaining * minRate

		private fun nearestVantage(cell: Long): Double {
			val x = BlockPos.getX(cell) + 0.5
			val y = BlockPos.getY(cell).toDouble()
			val z = BlockPos.getZ(cell) + 0.5
			var nearest = Double.MAX_VALUE
			for (i in vantageCells.indices) {
				val dx = vantageX[i] - x
				val dy = vantageY[i] - y
				val dz = vantageZ[i] - z
				val squared = dx * dx + dy * dy + dz * dz
				if (squared < nearest) nearest = squared
			}
			return sqrt(nearest)
		}

		/** Distance from the cell's feet to the goal block centre (or the goal point). */
		private fun goalDistance(cell: Long): Double {
			val dx = BlockPos.getX(cell) + 0.5 - goalCenterX
			val dy = BlockPos.getY(cell) - (goal.y + 0.5)
			val dz = BlockPos.getZ(cell) + 0.5 - goalCenterZ
			return sqrt(dx * dx + dy * dy + dz * dz)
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
	 * Inflation of the admissible heuristic: plans cost at most 2× the optimum, but the search heads for the goal
	 * instead of proving optimality across every teleport-reachable node, which the budget cannot afford. The
	 * straight-line bound assumes every hop reaches its full range, so the inflated value is still rarely above
	 * the real remaining cost in a jungle.
	 */
	private const val HEURISTIC_WEIGHT = HideonleafPlanRequest.DEFAULT_HEURISTIC_WEIGHT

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

	/** Void-gap check around transmission landings (see [HideonleafRays.edgeColumns]); only the void result is used. */
	private const val AOTV_EDGE_DEPTH = 6
	private const val AOTV_VOID_DEPTH = 24

	/** Ticks per block of goal distance added to the etherwarp heuristic so equal-h plateaus lean towards the goal. */
	private const val TIE_TICKS_PER_BLOCK = 0.02

	/** Within this distance of a vantage a cell counts as standing on it (the next walk or hop covers the rest). */
	private const val VANTAGE_SLACK = 1.5

	/** A fallback partial plan to the node nearest the goal must gain at least this many blocks. */
	private const val MIN_PARTIAL_GAIN = 3.0
	private const val MAX_VANTAGES = 16
	private const val MAX_VANTAGE_CHECKS = 48
	private const val MAX_VANTAGE_CANDIDATES = 800
	private const val VANTAGE_MIN_DISTANCE = 1.5
	private const val VANTAGE_STEP = 0.3

	/** Backward vantage rays from the goal's top face: elevation 3–87° in 6° rows, yaw 8°/cos(elevation) apart. */
	private val VANTAGE_RAYS: List<DoubleArray> = buildList {
		var elevation = 3.0
		while (elevation < 90.0) {
			val cos = kotlin.math.cos(Math.toRadians(elevation))
			val sin = kotlin.math.sin(Math.toRadians(elevation))
			val yawStep = (8.0 / cos).coerceAtMost(120.0)
			var yaw = 0.0
			while (yaw < 360.0) {
				val radians = Math.toRadians(yaw)
				add(doubleArrayOf(kotlin.math.cos(radians) * cos, sin, kotlin.math.sin(radians) * cos))
				yaw += yawStep
			}
			elevation += 6.0
		}
	}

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
	/** Transmission fan: yaw step, the per-search pitch nudge, and the near-vertical "hop up" ray's pitch range. */
	private const val AOTV_FAN_YAW_STEP = 22.5f
	private const val AOTV_FAN_PITCH_JITTER = 2.0f
	private const val AOTV_UP_PITCH_MIN = -89.5f
	private const val AOTV_UP_PITCH_MAX = -87.5f
	private val AOTV_FAN_PITCHES = floatArrayOf(-70.0f, -50.0f, -32.0f, -16.0f, -4.0f, 10.0f, 28.0f, 50.0f)

	private fun buildAotvFan(yawPhase: Float, pitchOffset: Float, random: java.util.Random): List<HideonleafRays.FanRay> = buildList {
		// Never exactly straight up: a hand does not stop on -90.0.
		val upYaw = random.nextFloat() * 360.0f - 180.0f
		val upPitch = AOTV_UP_PITCH_MIN + random.nextFloat() * (AOTV_UP_PITCH_MAX - AOTV_UP_PITCH_MIN)
		val straightUp = EtherwarpRays.look(upYaw, upPitch)
		add(HideonleafRays.FanRay(upYaw, upPitch, straightUp[0], straightUp[1], straightUp[2]))
		for (basePitch in AOTV_FAN_PITCHES) {
			val pitch = basePitch + pitchOffset
			var yaw = -180.0f + yawPhase
			while (yaw < 180.0f + yawPhase) {
				val direction = EtherwarpRays.look(yaw, pitch)
				add(HideonleafRays.FanRay(yaw, pitch, direction[0], direction[1], direction[2]))
				yaw += AOTV_FAN_YAW_STEP
			}
		}
	}
}
