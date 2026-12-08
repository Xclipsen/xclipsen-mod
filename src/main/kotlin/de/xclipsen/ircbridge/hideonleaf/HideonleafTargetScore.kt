package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.ActionBarStats
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.TravelPlan
import de.xclipsen.ircbridge.automation.travel.TravelPlanRequest
import de.xclipsen.ircbridge.automation.travel.TravelTiming
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.monster.Shulker
import java.util.Locale
import java.util.Random
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Scores visible Hideonleafs by the expected ticks until the next fight can start: travel (a fresh complete plan's
 * cost from about the current position, a direct etherwarp, or an estimate from the distance and the hop reach) plus
 * the wait for the mana the travel and the escape need, plus a small risk penalty for spots that failed earlier.
 * The fight itself takes about the same time for every Hideonleaf, so it is left out. Runs only on target choices
 * (a handful of raycasts per candidate within etherwarp range), never per frame.
 *
 * All three travel sources are wall-clock ticks on one scale, so a planned candidate and an estimated rival compare
 * fairly: the direct etherwarp and the estimate are built from [TravelTiming] (with the real camera turn), the
 * estimate's hop count and per-hop remainder and the plan's share are calibrated on the planner benchmark's replayed
 * trips (docs/hideonleaf-planner.md, "Target choice").
 */
internal object HideonleafTargetScore {
	class Candidate(
		val shulker: Shulker,
		/** Spot key ([HideonleafTargets.spotKey]) of the shulker's cell. */
		val spot: Long,
		val distance: Double,
		val travelTicks: Double,
		val manaWaitTicks: Double,
		val riskTicks: Double,
		/** How the travel was priced: plan, direct or estimate. */
		val source: String,
		/** Why it may not be picked (done, cooldown, player ...), or null. */
		val excluded: String?,
	) {
		val score: Double
			get() = travelTicks + manaWaitTicks + riskTicks

		fun text(): String =
			"${shulker.id}@${HideonleafDebug.cell(spot)}:d=${HideonleafDebug.d2(distance)}" +
				if (excluded != null) ":excluded($excluded)" else
					":score=${HideonleafDebug.d2(score)}(travel=${HideonleafDebug.d2(travelTicks)}/$source mana=${HideonleafDebug.d2(manaWaitTicks)} risk=${HideonleafDebug.d2(riskTicks)})"
	}

	/** Travel cost of a complete plan for one shulker, from where it was planned. */
	private class PlannedCost(val x: Double, val y: Double, val z: Double, val travelTicks: Double, val manaSpent: Int, val atMs: Long)

	private val plannedCosts = HashMap<UUID, PlannedCost>()

	/** The shulker's cell exactly like the bot's target (box centre, floor of the box bottom). */
	fun cellOf(shulker: Shulker): Long =
		shulker.boundingBox.let { BlockPos.containing(it.center.x, it.minY + 1.0E-4, it.center.z).asLong() }

	/** Remembers a complete plan's cost for [id] (pre-plans and approach plans), so the next choice can use it. */
	fun rememberPlan(id: UUID, startX: Double, startY: Double, startZ: Double, plan: TravelPlan) {
		if (!plan.complete || plan.steps.isEmpty()) return
		plannedCosts[id] = PlannedCost(startX, startY, startZ, planTravel(plan), plan.manaSpent, System.currentTimeMillis())
		if (plannedCosts.size > MAX_PLANNED_COSTS) {
			val now = System.currentTimeMillis()
			plannedCosts.values.removeIf { now - it.atMs > PLAN_COST_MAX_AGE_MS }
		}
	}

	fun clear() {
		plannedCosts.clear()
	}

	/**
	 * Travel ticks of a complete [plan]: its cost without the mana prices (the flat price per point and the surcharge
	 * for waits and reserve dips are no travel time; the mana wait is scored on its own), times [PLAN_TRAVEL_SHARE].
	 */
	fun planTravel(plan: TravelPlan): Double =
		((plan.ticks - plan.manaSurchargeTicks - plan.manaSpent * TravelPlanRequest.MANA_TICKS) * PLAN_TRAVEL_SHARE).coerceAtLeast(0.0)

	/**
	 * Travel ticks of a direct etherwarp from rest with the camera [turnDegrees] off its aim at [lookSpeed]: the turn
	 * (at least the sneak), the click, the teleport latency and the grounding tick, as the planner prices it.
	 */
	fun directTicks(turnDegrees: Double, lookSpeed: Double): Double =
		maxOf(TravelTiming.turnTicks(turnDegrees) / lookSpeed, TravelTiming.SNEAK) + ETHER_SHOT_TICKS

	/** Hops an unplanned route of [distance] blocks is estimated to take: routes wind around terrain, so a hop covers a share of the [range]. */
	fun estimatedHops(distance: Double, range: Double, etherwarp: Boolean): Int =
		ceil(distance / (range * if (etherwarp) ETHER_REACH_FRACTION else AOTV_REACH_FRACTION)).toInt().coerceAtLeast(1)

	/**
	 * Travel ticks of a route not planned yet: the planning latency, a first hop like [directTicks] with the camera
	 * [turnDegrees] off the target, and every further hop its shot plus [HOP_EXTRA_TICKS].
	 */
	fun estimateTicks(distance: Double, turnDegrees: Double, lookSpeed: Double, etherwarp: Boolean, range: Double): Double {
		val shot = if (etherwarp) ETHER_SHOT_TICKS else AOTV_SHOT_TICKS
		val turn = maxOf(TravelTiming.turnTicks(turnDegrees) / lookSpeed, if (etherwarp) TravelTiming.SNEAK else 0.0)
		return PLAN_LATENCY_TICKS + turn + shot + (estimatedHops(distance, range, etherwarp) - 1) * (shot + HOP_EXTRA_TICKS)
	}

	/**
	 * Scores every shulker in [shulkers] from the player's position; [exclusion] names why one may not be picked
	 * (scored candidates with an exclusion are kept for the debug line), [directBanned] reports banned direct edges.
	 */
	fun evaluate(
		player: LocalPlayer,
		cells: WarpCells,
		aotv: AotvItems.Aotv,
		shulkers: List<Shulker>,
		fromCell: Long,
		exclusion: (Shulker, Long) -> String?,
		directBanned: (Long, Long) -> Boolean,
	): List<Candidate> {
		val now = System.currentTimeMillis()
		val mana = ActionBarStats.currentMana()
		val regen = ActionBarStats.manaRegenPerTick()
		val reserve = if (aotv.etherwarp) aotv.etherwarpManaCost else aotv.transmissionManaCost
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
		val lookSpeed = HumanRotation.speedFactor
		val result = ArrayList<Candidate>(shulkers.size)
		for (shulker in shulkers) {
			val cell = cellOf(shulker)
			val spot = HideonleafTargets.spotKey(cell)
			val ground = BlockPos.offset(cell, 0, -1, 0)
			val gx = BlockPos.getX(ground) + 0.5
			val gy = BlockPos.getY(ground) + 1.0
			val gz = BlockPos.getZ(ground) + 0.5
			val distance = sqrt((player.x - gx) * (player.x - gx) + (player.y - gy) * (player.y - gy) + (player.z - gz) * (player.z - gz))
			val excluded = exclusion(shulker, spot)
			if (excluded != null) {
				result += Candidate(shulker, spot, distance, 0.0, 0.0, 0.0, "-", excluded)
				continue
			}
			val planned = plannedCosts[shulker.uuid]?.takeIf {
				now - it.atMs <= PLAN_COST_MAX_AGE_MS && sqrt(player.distanceToSqr(it.x, it.y, it.z)) <= PLAN_COST_REUSE_DISTANCE
			}
			var travel: Double
			var manaSpend: Int
			var source: String
			val directAim = if (planned == null && aotv.etherwarp && distance <= aotv.etherwarpRange + DIRECT_RANGE_SLACK && !directBanned(fromCell, ground)) {
				EtherwarpRays.aimAt(cells, player.x, eyeY, player.z, ground, aotv.etherwarpRange)
			} else {
				null
			}
			if (planned != null) {
				travel = planned.travelTicks
				manaSpend = planned.manaSpent
				source = "plan"
			} else if (directAim != null) {
				travel = directTicks(TravelTiming.angle(player.yRot, player.xRot, directAim[0], directAim[1]), lookSpeed)
				manaSpend = aotv.etherwarpManaCost
				source = "direct"
			} else {
				val range = if (aotv.etherwarp) aotv.etherwarpRange else aotv.transmissionRange
				val hops = estimatedHops(distance, range, aotv.etherwarp)
				val towards = EtherwarpRays.rotationTo(player.x, eyeY, player.z, gx, gy, gz)
				travel = estimateTicks(distance, TravelTiming.angle(player.yRot, player.xRot, towards[0], towards[1]), lookSpeed, aotv.etherwarp, range)
				manaSpend = hops * (if (aotv.etherwarp) aotv.etherwarpManaCost else aotv.transmissionManaCost)
				source = "estimate(${hops}h)"
			}
			// Mana: what the travel and the escape after the entry need, minus what regenerates on the way.
			val manaWait = if (mana >= 0 && regen > 0.0) {
				val deficit = manaSpend + reserve - mana - regen * travel
				if (deficit > 0.0) deficit / regen else 0.0
			} else {
				0.0
			}
			val risk = HideonleafTargets.failureCount(spot) * FAILURE_RISK_TICKS
			result += Candidate(shulker, spot, distance, travel, manaWait, risk, source, null)
		}
		return result
	}

	/**
	 * Hysteresis: the best candidate replaces the [incumbentId] candidate (the current target or the pre-planned next
	 * one) only when it is better by [switchGain] of the incumbent's score. A fresh choice (no viable incumbent) and a
	 * switch draw near the best with [variation] ([HideonleafVariation.pickNearBest], logged as VARY [context]), never a
	 * candidate the next re-evaluation would switch away from again; variation 0 always takes the best.
	 */
	fun pick(
		candidates: List<Candidate>,
		incumbentId: UUID?,
		variation: Double = 0.0,
		random: Random = HideonleafVariation.random,
		context: String = "target",
	): Pair<Candidate?, String> {
		val viable = candidates.filter { it.excluded == null }
		val best = viable.minByOrNull { it.score } ?: return null to "no viable candidate"
		val incumbent = incumbentId?.let { id -> viable.firstOrNull { it.shulker.uuid == id } }
		if (incumbent === best) return best to "best (incumbent)"
		if (incumbent == null) {
			val chosen = nearBest(viable, best, variation, random, context)
			return chosen to if (chosen === best) "best score" else "varied near the best"
		}
		val gain = incumbent.score - best.score
		val needed = switchGain(incumbent.score)
		if (gain < needed) {
			return incumbent to "kept incumbent: best ${best.shulker.id} only ${HideonleafDebug.d2(gain)}t better (needs ${HideonleafDebug.d2(needed)})"
		}
		val chosen = nearBest(viable.filter { incumbent.score - it.score >= needed }, best, variation, random, context)
		return chosen to "${if (chosen === best) "best score" else "varied near the best"}, ${HideonleafDebug.d2(incumbent.score - chosen.score)}t " +
			"better than incumbent ${incumbent.shulker.id} (needed ${HideonleafDebug.d2(needed)})"
	}

	/** Gain over an incumbent with [incumbentScore] a better candidate needs before the target switches. */
	fun switchGain(incumbentScore: Double): Double = maxOf(SWITCH_MIN_GAIN_TICKS, incumbentScore * SWITCH_GAIN_FRACTION)

	/** Whether the hysteresis keeps an incumbent with [score] against a best candidate with [bestScore]. */
	fun keptAgainst(score: Double, bestScore: Double): Boolean = score - bestScore < switchGain(score)

	/**
	 * A weighted draw near [best] among [pool] (which holds it). Candidates the hysteresis would drop again (see
	 * [keptAgainst]) are left out, so a drawn target is kept like any other.
	 */
	private fun nearBest(pool: List<Candidate>, best: Candidate, variation: Double, random: Random, context: String): Candidate {
		if (pool.size < 2 || HideonleafVariation.clamp(variation) <= 0.0) return best
		val scores = DoubleArray(pool.size) { i ->
			val score = pool[i].score
			if (keptAgainst(score, best.score)) score else Double.NaN
		}
		val index = HideonleafVariation.pickNearBest(scores, variation, random)
		val chosen = if (index >= 0) pool[index] else best
		if (chosen !== best) {
			HideonleafDebug.log {
				val gap = chosen.score - best.score
				val margin = HideonleafVariation.maxGap(variation, best.score)
				"VARY $context #${1 + pool.count { it.score < chosen.score }} of ${pool.size} " +
					"(+${percent(gap, best.score)} % expected time): shulker:${chosen.shulker.id} ${HideonleafDebug.d2(chosen.score)}t instead of " +
					"shulker:${best.shulker.id} ${HideonleafDebug.d2(best.score)}t; ${scores.count { !it.isNaN() && it - best.score <= margin }} " +
					"within ${HideonleafDebug.d2(margin)}t"
			}
		}
		return chosen
	}

	private fun percent(gap: Double, base: Double): String = String.format(Locale.ROOT, "%.0f", gap * 100.0 / maxOf(base, 1.0))

	private const val DIRECT_RANGE_SLACK = 1.5
	/** Click, teleport latency and grounding tick of one etherwarp or transmission ([TravelTiming]). */
	private const val ETHER_SHOT_TICKS = TravelTiming.ETHER_CLICK + TravelTiming.TELEPORT_LATENCY + TravelTiming.GROUND
	private const val AOTV_SHOT_TICKS = TravelTiming.AOTV_CLICK + TravelTiming.TELEPORT_LATENCY + TravelTiming.GROUND
	/**
	 * Estimated hops: straight distance (feet to the block's top) over this share of the hop range. On the planner
	 * benchmark's trips onto a shulker's block (698 per configuration, 18 blocks per etherwarp in the median at range
	 * 61) 0.37 leaves the estimated hop count unbiased: mean error -0.02 hops at variation 0, +0.01 at 0.5.
	 * Transmission-only routes are not measured: they keep the earlier 0.6.
	 */
	private const val ETHER_REACH_FRACTION = 0.37
	private const val AOTV_REACH_FRACTION = 0.6
	/**
	 * Every hop after the first takes its shot plus this: the turn its pre-turn did not hide and the walks between
	 * hops. Benchmark median over the multi-hop trips, per further hop beyond the first hop as estimated: 4.3-4.4.
	 */
	private const val HOP_EXTRA_TICKS = 4.4
	/** Planning latency before an estimated route starts: the planner's search budget (250 ms = 5 ticks), its worst case. */
	private const val PLAN_LATENCY_TICKS = TravelPlanRequest.DEFAULT_BUDGET_MS / 50.0
	/**
	 * Share of a plan's cost (without mana prices) the bot's trip takes: the plan carries a settle allowance per hop
	 * and the route noise. On the benchmark's trips with one complete plan the plan's travel is then 0.1 ticks below
	 * the replayed travel on average (ratio median 0.99, p10 0.95, p90 1.06).
	 */
	private const val PLAN_TRAVEL_SHARE = 0.95
	/** Expected-time penalty per earlier failure at the spot (its cooldown already expired). */
	private const val FAILURE_RISK_TICKS = 60.0
	/**
	 * Least gain a switch needs: one estimated etherwarp hop, the step an estimate takes when the straight distance
	 * crosses a reach boundary. Measured on the benchmark's trips from a common start (docs/hideonleaf-planner.md,
	 * "Target choice"): the earlier 40 ticks almost never let a rival replace a pre-planned incumbent.
	 */
	const val SWITCH_MIN_GAIN_TICKS = ETHER_SHOT_TICKS + HOP_EXTRA_TICKS
	const val SWITCH_GAIN_FRACTION = 0.25
	private const val PLAN_COST_REUSE_DISTANCE = 1.5
	private const val PLAN_COST_MAX_AGE_MS = 15_000L
	private const val MAX_PLANNED_COSTS = 32
}
