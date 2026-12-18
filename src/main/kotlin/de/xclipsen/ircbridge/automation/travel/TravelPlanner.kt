package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
import it.unimi.dsi.fastutil.HashCommon
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

internal enum class TravelStepKind { WALK, ETHER, AOTV }

/** One move: [to] is the feet cell afterwards; teleports carry the planned rotation and etherwarp target block. */
internal class TravelStep(
	val kind: TravelStepKind,
	val to: Long,
	val target: Long = EtherwarpRays.NONE,
	val yaw: Float = 0.0f,
	val pitch: Float = 0.0f,
	/** Instant transmission only: predicted feet position right after the teleport, before falling. */
	val landing: DoubleArray? = null,
)

internal class TravelGoal(val kind: Kind, val x: Int, val y: Int, val z: Int, val radius: Double) {
	enum class Kind {
		/** Etherwarp onto block (x, y, z); the goal node is its landing cell. */
		ETHER_ONTO,
		/** Reach a cell within [radius] of (x, y, z). */
		NEAR,
		/** Reach a cell within [radius] horizontally of (x, z); y is unknown. */
		NEAR_COLUMN,
	}
}

internal class TravelPlanRequest(
	val id: Long,
	val start: Long,
	/** Exact feet position of the player; used for the rays of the first expansion. */
	val startX: Double,
	val startY: Double,
	val startZ: Double,
	val goal: TravelGoal,
	val etherRange: Double,
	val aotvRange: Double,
	val allowEther: Boolean,
	val allowAotv: Boolean,
	/** Cells occupied by mobs the route must avoid: solid for walking, never an etherwarp landing except for the goal. */
	val blocked: LongOpenHashSet,
	/** Walk cost per block relative to vanilla; lower when the player is fast (Speed). */
	val walkCostPerBlock: Double = 1.0,
	/**
	 * Teleport edges (see [TravelPlanner.edgeKey]: from-cell and etherwarp target or transmission landing cell)
	 * whose fresh prediction failed repeatedly in the executor; the planner never offers them again while banned.
	 */
	val bannedEdges: LongOpenHashSet = LongOpenHashSet(),
	val etherwarpManaCost: Int = 90,
	val transmissionManaCost: Int = 45,
	val budgetMs: Long = DEFAULT_BUDGET_MS,
	/** Mana shown on the action bar when the plan was requested, or -1 when unknown (then mana only has its flat price). */
	val mana: Int = -1,
	val maxMana: Int = -1,
	/** Estimated mana regenerated per client tick (see [de.xclipsen.ircbridge.automation.ActionBarStats.manaRegenPerTick]). */
	val manaRegenPerTick: Double = 1.0,
	/** Mana kept back for the escape after the entry: spending into it is priced like waiting for it. */
	val manaReserve: Int = 0,
	/** Seed of this search's small route noise and transmission fan phase, so equal routes do not repeat exactly. */
	val routeSeed: Long = kotlin.random.Random.nextLong(),
	/**
	 * The host's variation (0..1) when the plan was requested: raises the route noise above its fixed share (see
	 * [RouteNoise.routeNoiseShare]). Read on the client thread and carried here, like [routeSeed].
	 */
	val routeVariation: Double = 0.0,
	/**
	 * Inflation of the heuristic for this search; above [DEFAULT_HEURISTIC_WEIGHT] the search is greedier (cheaper,
	 * less optimal), which suits goals that only need to be approached roughly, like a scouting vantage.
	 */
	val heuristicWeight: Double = DEFAULT_HEURISTIC_WEIGHT,
	/**
	 * Camera rotation when the plan was requested: the first hop's turn starts there (NaN when unknown, then every
	 * first hop is priced with the same typical turn).
	 */
	val cameraYaw: Float = Float.NaN,
	val cameraPitch: Float = Float.NaN,
	/** Movement speed attribute (Hypixel Speed 350 reads 0.35); NaN derives it from [walkCostPerBlock]. */
	val movementSpeed: Double = Double.NaN,
	/**
	 * Camera turn speed factor ([de.xclipsen.ircbridge.automation.HumanRotation.speedFactor], the host's look speed):
	 * every turn the planner prices takes 1 / this as long. Out-of-range values fall back to its bounds, NaN to 1.
	 */
	lookSpeed: Double = 1.0,
	/**
	 * The Autostep Talisman is on ([Autostep.available]): walks step up a rise of up to a full block instead of
	 * jumping it ([Autostep.plannedStepUp]), and coasting feet step onto a block up to that high.
	 */
	val autostep: Boolean = false,
	/** Columns no route may stand in or land on (the host's no-go zones). */
	val noGo: NoGoColumns = NoGoColumns.NONE,
	/**
	 * Ticks added to the cost of every teleport (a host that first swaps away from the item in its hand and back), so a
	 * teleport has to save more than that over walking. NaN and negative values count as 0, the most as
	 * [MAX_TELEPORT_SURCHARGE_TICKS].
	 */
	teleportSurchargeTicks: Double = 0.0,
	/**
	 * Most node expansions before the search stops with the best partial route. Walk-only searches are cheap per node
	 * and may take more ([TravelTrip] walking guides); kept within [MIN_EXPANSIONS]..[MAX_EXPANSIONS].
	 */
	maxExpansions: Int = DEFAULT_MAX_EXPANSIONS,
	/**
	 * How the walk runs are planned and walked ([WalkProfile]): the default [WalkProfile.CAREFUL] plans exactly as
	 * before; [WalkProfile.FOLLOW] adds a turn cost for a moving run and diagonal step-ups with the Autostep Talisman,
	 * and ships the runs' string-pulled legs ([TravelPlan.followWalks]).
	 */
	val walkProfile: WalkProfile = WalkProfile.CAREFUL,
	/**
	 * Follow profile: ticks since the server last saw the sneak ([Autostep.unsneakedTicks]). Until [Autostep.SETTLE_TICKS]
	 * have passed (counted on along the route's planned ticks) the step height may still be vanilla's: no step-up is
	 * planned there, the walk jumps.
	 */
	val sinceSneakTicks: Int = Int.MAX_VALUE,
) {
	val lookSpeed: Double = if (lookSpeed.isNaN()) 1.0 else lookSpeed.coerceIn(MIN_LOOK_SPEED, MAX_LOOK_SPEED)
	val teleportSurchargeTicks: Double =
		if (teleportSurchargeTicks.isNaN()) 0.0 else teleportSurchargeTicks.coerceIn(0.0, MAX_TELEPORT_SURCHARGE_TICKS)
	val maxExpansions: Int = maxExpansions.coerceIn(MIN_EXPANSIONS, MAX_EXPANSIONS)

	/**
	 * All planner costs are client ticks of wall-clock time ([TravelTiming]). A typical hop from a landing to the
	 * next: one precise camera re-settle on the fresh aim (the rest of the turn happened during the teleport), the
	 * click, the teleport latency and the grounding tick, plus the flat mana price ([MANA_TICKS] per point) so a single
	 * instant transmission still beats an etherwarp when it is enough. The search prices each edge exactly (camera
	 * turns, walk start-up and rest, falls, waits for mana and dips into [manaReserve]); these flat values are the route
	 * noise base and the heuristic's per-hop cost.
	 */
	val etherwarpCost: Double = HOP_TICKS + TravelTiming.ETHER_CLICK + etherwarpManaCost * MANA_TICKS
	val transmissionCost: Double = HOP_TICKS + TravelTiming.AOTV_CLICK + transmissionManaCost * MANA_TICKS

	/** Movement speed the walk costs are priced with: [movementSpeed], or vanilla walking speed over [walkCostPerBlock]. */
	val walkSpeed: Double = if (movementSpeed.isNaN() || movementSpeed <= 0.0) VANILLA_WALK_SPEED / walkCostPerBlock.coerceAtLeast(0.05) else movementSpeed

	/** Ticks per walked block, sprinting at [walkSpeed] (0.35: about one block per tick). */
	val walkTicksPerBlock: Double = 1.0 / TravelTiming.sprintBlocksPerTick(walkSpeed)

	val cancelled = AtomicBoolean(false)

	/** Whether mana is known, so the planner prices waiting for it and dipping into [manaReserve]. */
	val manaAware: Boolean
		get() = mana >= 0 && manaRegenPerTick > 0.0

	companion object {
		/**
		 * Search time limit. The benchmark's searches end at the goal in ~8 ms (p50); the few that run out of time
		 * (5 %) were just as complete at 250 ms as at 400 ms (docs/travel-planner.md).
		 */
		const val DEFAULT_BUDGET_MS = 250L
		const val DEFAULT_HEURISTIC_WEIGHT = 2.0

		/** Node expansions of a search, see [maxExpansions]; the default is the one every search had before. */
		const val DEFAULT_MAX_EXPANSIONS = 30_000
		const val MIN_EXPANSIONS = 1_000
		const val MAX_EXPANSIONS = 200_000

		/** A hop without its click: the camera re-settle, the teleport latency and the grounding tick. */
		private const val HOP_TICKS = TravelTiming.CORRECTION + TravelTiming.TELEPORT_LATENCY + TravelTiming.GROUND
		const val MANA_TICKS = 0.04

		private const val VANILLA_WALK_SPEED = 0.1

		const val MAX_TELEPORT_SURCHARGE_TICKS = 200.0

		/** Bounds of [lookSpeed], those of HumanRotation.speedFactor. */
		private const val MIN_LOOK_SPEED = 0.25
		private const val MAX_LOOK_SPEED = 2.0
	}
}

internal class TravelPlan(
	val id: Long,
	val steps: List<TravelStep>,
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
	/** [WalkProfile.FOLLOW]: the string-pulled legs of each walk run, in step order (empty for the careful profile). */
	val followWalks: List<FollowWalk> = emptyList(),
)

/**
 * Route planner of the bots (Hideonleaf, Spot Farming): runs [RouteSearch] on one bounded background thread against a
 * [SnapshotView]. The search is a staged A* over standing cells (at rest or still moving after a walk) with
 * walk, etherwarp and instant-transmission edges, priced in ticks by the Hypixel timing model [TravelTiming]; the
 * heuristic is inflated by [TravelPlanRequest.heuristicWeight]. Every node uses its real standing height
 * ([TravelRays.feetY]), so a slab cell casts its rays from half a block lower exactly like the bot does.
 *
 * For an etherwarp goal the search first collects vantage cells: standable cells whose sneaking eye has a verified
 * etherwarp aim at the goal block (found by marching rays backwards from its top face). The heuristic then leads to
 * the nearest vantage, and every expanded node casts a directed ray at each vantage's ground block. Returns the
 * partial path to the node with the least remaining heuristic (or, failing that, the one nearest the goal) when the
 * budget runs out. docs/travel-planner.md describes the design, the cost model and the benchmark.
 */
internal object TravelPlanner {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/travel")

	/** Route requests and the farm bot's path-time requests ([PlannerQueue]: a path-time request never displaces a route). */
	private val queue = PlannerQueue()

	/** The one planner thread, started with the first request. */
	private val worker: Thread by lazy {
		Thread(::work, "xclipsen-travel-planner").apply {
			isDaemon = true
			start()
		}
	}

	private fun work() {
		while (true) {
			val work = queue.take() ?: return
			try {
				work.task.run()
			} catch (exception: Exception) {
				LOGGER.warn("Travel planner work failed", exception)
			} finally {
				queue.done()
			}
		}
	}

	/** Queues the request; the callback runs on the client thread. Returns false when the planner is shut down. */
	fun submit(request: TravelPlanRequest, view: SnapshotView, callback: (TravelPlan) -> Unit): Boolean {
		val queued = queue.offerRoute {
			if (request.cancelled.get()) return@offerRoute
			val plan = try {
				plan(request, view)
			} catch (exception: Exception) {
				LOGGER.warn("Travel planner failed", exception)
				TravelPlan(request.id, emptyList(), false, 0, 0L)
			}
			Minecraft.getInstance().execute { callback(plan) }
		}
		if (queued) worker
		return queued
	}

	/**
	 * Queues a path-time request ([PathTimes], the farm bot's target choice): [work] runs on the planner thread and
	 * [callback] gets its result on the client thread. False when it was skipped because a route request waits or runs
	 * (the caller keeps its last result and tries again on its next interval), or the planner is shut down.
	 */
	fun <T> submitPathTimes(work: () -> T, callback: (T) -> Unit): Boolean {
		val queued = queue.offerPathTime {
			val result = try {
				work()
			} catch (exception: Exception) {
				LOGGER.warn("Path-time request failed", exception)
				return@offerPathTime
			}
			Minecraft.getInstance().execute { callback(result) }
		}
		if (queued) worker
		return queued
	}

	/** Whether a route request waits or runs (a path-time request would be skipped now). */
	val routeBusy: Boolean
		get() = queue.routeBusy

	/** What the queue has seen (routes, path-time requests, skips; none displaced a route). */
	fun queueCounts(): PlannerQueue.Counts = queue.counts()

	fun shutdown() {
		queue.shutdown()
	}

	/** Identity of a teleport edge: the from-cell and the etherwarp target block (or the transmission landing cell). */
	fun edgeKey(from: Long, to: Long): Long = HashCommon.mix(from) * 31L + HashCommon.mix(to)

	/** Search storage reused by every plan of a thread: in the game only the planner thread plans. */
	private val arenas = ThreadLocal.withInitial(::SearchArena)

	fun plan(request: TravelPlanRequest, cells: WarpCells): TravelPlan {
		val plan = RouteSearch(request, cells, System.nanoTime(), arenas.get()).run()
		LOGGER.debug(
			"Travel plan {}: complete={}, steps={}, expanded={}, {} ms",
			plan.id, plan.complete, plan.steps.size, plan.expanded, plan.millis,
		)
		return plan
	}
}
