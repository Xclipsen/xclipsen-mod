package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
import it.unimi.dsi.fastutil.HashCommon
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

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
	/**
	 * Camera rotation when the plan was requested: the first hop's turn starts there (NaN when unknown, then every
	 * first hop is priced with the same typical turn).
	 */
	val cameraYaw: Float = Float.NaN,
	val cameraPitch: Float = Float.NaN,
	/** Movement speed attribute (Hypixel Speed 350 reads 0.35); NaN derives it from [walkCostPerBlock]. */
	val movementSpeed: Double = Double.NaN,
	/**
	 * Camera turn speed factor ([de.xclipsen.ircbridge.automation.HumanRotation.speedFactor], the macro's Look Speed):
	 * every turn the planner prices takes 1 / this as long. Out-of-range values fall back to its bounds, NaN to 1.
	 */
	lookSpeed: Double = 1.0,
) {
	val lookSpeed: Double = if (lookSpeed.isNaN()) 1.0 else lookSpeed.coerceIn(MIN_LOOK_SPEED, MAX_LOOK_SPEED)

	/**
	 * All planner costs are client ticks of wall-clock time ([HideonleafTiming]). A typical hop from a landing to the
	 * next: one precise camera re-settle on the fresh aim (the rest of the turn happened during the teleport), the
	 * click, the teleport latency and the grounding tick, plus the flat mana price ([MANA_TICKS] per point) so a single
	 * instant transmission still beats an etherwarp when it is enough. The search prices each edge exactly (camera
	 * turns, walk start-up and rest, falls, [manaPrice]'s rise as mana runs low); these flat values are the route noise
	 * base and the heuristic's per-hop cost.
	 */
	val etherwarpCost: Double = HOP_TICKS + HideonleafTiming.ETHER_CLICK + etherwarpManaCost * MANA_TICKS
	val transmissionCost: Double = HOP_TICKS + HideonleafTiming.AOTV_CLICK + transmissionManaCost * MANA_TICKS

	/** Movement speed the walk costs are priced with: [movementSpeed], or vanilla walking speed over [walkCostPerBlock]. */
	val walkSpeed: Double = if (movementSpeed.isNaN() || movementSpeed <= 0.0) VANILLA_WALK_SPEED / walkCostPerBlock.coerceAtLeast(0.05) else movementSpeed

	/** Ticks per walked block, sprinting at [walkSpeed] (0.35: about one block per tick). */
	val walkTicksPerBlock: Double = 1.0 / HideonleafTiming.sprintBlocksPerTick(walkSpeed)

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
		/**
		 * Search time limit. The benchmark's searches end at the goal in ~8 ms (p50); the few that run out of time
		 * (5 %) were just as complete at 250 ms as at 400 ms (docs/hideonleaf-planner.md).
		 */
		const val DEFAULT_BUDGET_MS = 250L
		const val DEFAULT_HEURISTIC_WEIGHT = 2.0

		/** A hop without its click: the camera re-settle, the teleport latency and the grounding tick. */
		private const val HOP_TICKS = HideonleafTiming.CORRECTION + HideonleafTiming.TELEPORT_LATENCY + HideonleafTiming.GROUND
		const val MANA_TICKS = 0.04

		/** Mana price starts rising once less than this share of the maximum is left above the reserve. */
		private const val MANA_SOFT_FRACTION = 0.5
		private const val VANILLA_WALK_SPEED = 0.1

		/** Bounds of [lookSpeed], those of HumanRotation.speedFactor. */
		private const val MIN_LOOK_SPEED = 0.25
		private const val MAX_LOOK_SPEED = 2.0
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
 * Route planner of the Hideonleaf bot: runs [HideonleafRouteSearch] on one bounded background thread against a
 * [HideonleafSnapshotView]. The search is a staged A* over standing cells (at rest or still moving after a walk) with
 * walk, etherwarp and instant-transmission edges, priced in ticks by the Hypixel timing model [HideonleafTiming]; the
 * heuristic is inflated by [HideonleafPlanRequest.heuristicWeight]. Every node uses its real standing height
 * ([HideonleafRays.feetY]), so a slab cell casts its rays from half a block lower exactly like the bot does.
 *
 * For an etherwarp goal the search first collects vantage cells: standable cells whose sneaking eye has a verified
 * etherwarp aim at the goal block (found by marching rays backwards from its top face). The heuristic then leads to
 * the nearest vantage, and every expanded node casts a directed ray at each vantage's ground block. Returns the
 * partial path to the node with the least remaining heuristic (or, failing that, the one nearest the goal) when the
 * budget runs out. docs/hideonleaf-planner.md describes the design, the cost model and the benchmark.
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

	/** Search storage reused by every plan of a thread: in the game only the planner thread plans. */
	private val arenas = ThreadLocal.withInitial(::HideonleafSearchArena)

	fun plan(request: HideonleafPlanRequest, cells: WarpCells): HideonleafPlan {
		val plan = HideonleafRouteSearch(request, cells, System.nanoTime(), arenas.get()).run()
		LOGGER.debug(
			"Hideonleaf plan {}: complete={}, steps={}, expanded={}, {} ms",
			plan.id, plan.complete, plan.steps.size, plan.expanded, plan.millis,
		)
		return plan
	}
}
