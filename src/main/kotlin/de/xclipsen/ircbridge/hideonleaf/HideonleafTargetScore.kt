package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.EtherwarpRays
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
	fun rememberPlan(id: UUID, startX: Double, startY: Double, startZ: Double, plan: HideonleafPlan) {
		if (!plan.complete || plan.steps.isEmpty()) return
		val travel = (plan.ticks - plan.manaSurchargeTicks).coerceAtLeast(0.0)
		plannedCosts[id] = PlannedCost(startX, startY, startZ, travel, plan.manaSpent, System.currentTimeMillis())
		if (plannedCosts.size > MAX_PLANNED_COSTS) {
			val now = System.currentTimeMillis()
			plannedCosts.values.removeIf { now - it.atMs > PLAN_COST_MAX_AGE_MS }
		}
	}

	fun clear() {
		plannedCosts.clear()
	}

	/**
	 * Scores every shulker in [shulkers] from the player's position; [exclusion] names why one may not be picked
	 * (scored candidates with an exclusion are kept for the debug line), [directBanned] reports banned direct edges.
	 */
	fun evaluate(
		player: LocalPlayer,
		cells: WarpCells,
		aotv: HideonleafItems.Aotv,
		shulkers: List<Shulker>,
		fromCell: Long,
		exclusion: (Shulker, Long) -> String?,
		directBanned: (Long, Long) -> Boolean,
	): List<Candidate> {
		val now = System.currentTimeMillis()
		val mana = HideonleafItems.currentMana()
		val regen = HideonleafItems.manaRegenPerTick()
		val reserve = if (aotv.etherwarp) aotv.etherwarpManaCost else aotv.transmissionManaCost
		val eyeY = player.y + EtherwarpRays.SNEAK_EYE_HEIGHT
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
			if (planned != null) {
				travel = planned.travelTicks
				manaSpend = planned.manaSpent
				source = "plan"
			} else if (aotv.etherwarp && distance <= aotv.etherwarpRange + DIRECT_RANGE_SLACK && !directBanned(fromCell, ground) &&
				EtherwarpRays.aimAt(cells, player.x, eyeY, player.z, ground, aotv.etherwarpRange) != null
			) {
				travel = DIRECT_ETHER_TICKS
				manaSpend = aotv.etherwarpManaCost
				source = "direct"
			} else {
				val reach = (if (aotv.etherwarp) aotv.etherwarpRange else aotv.transmissionRange) * HOP_REACH_FRACTION
				val hops = ceil(distance / reach).toInt().coerceAtLeast(1)
				val hopTicks = if (aotv.etherwarp) ETHER_HOP_TICKS else AOTV_HOP_TICKS
				travel = PLAN_LATENCY_TICKS + hops * hopTicks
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

	/** Ticks of one direct etherwarp: aim, settle, click and the landing (the planner's etherwarp base cost). */
	private const val DIRECT_ETHER_TICKS = 15.0
	private const val DIRECT_RANGE_SLACK = 1.5
	/** Estimated hops: straight distance over this share of the hop range (routes zig-zag around terrain). */
	private const val HOP_REACH_FRACTION = 0.6
	private const val ETHER_HOP_TICKS = 18.0
	private const val AOTV_HOP_TICKS = 15.0
	/** Planning latency before an estimated route starts (the planner budget is 400 ms = 8 ticks). */
	private const val PLAN_LATENCY_TICKS = 8.0
	/** Expected-time penalty per earlier failure at the spot (its cooldown already expired). */
	private const val FAILURE_RISK_TICKS = 60.0
	const val SWITCH_MIN_GAIN_TICKS = 40.0
	const val SWITCH_GAIN_FRACTION = 0.25
	private const val PLAN_COST_REUSE_DISTANCE = 1.5
	private const val PLAN_COST_MAX_AGE_MS = 15_000L
	private const val MAX_PLANNED_COSTS = 32
}
