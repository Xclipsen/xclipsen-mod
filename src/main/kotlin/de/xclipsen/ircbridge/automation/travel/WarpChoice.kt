package de.xclipsen.ircbridge.automation.travel

import java.util.Locale
import kotlin.math.abs

/**
 * Whether a `/warp` shortens a trip, in ticks of the way. The way alone against the warp plus the way from its landing;
 * Speed, the AOTV and Jump Boost count by the time per block both ways are measured in. Pure.
 */
internal object WarpChoice {
	/** A way this short is never beaten by a warp. */
	const val MIN_WAY_TICKS = 150.0
	/** A warp from the command to walking again, until it was measured ([WarpMemory.warpTicks]). */
	const val WARP_TICKS = 50.0
	/** What a warp has to save, of both. */
	const val MIN_SAVED_TICKS = 100.0
	const val MIN_SAVED_SHARE = 0.25
	/** In a way without a map a block of height takes as long as this many across: stairs and slopes wind, drops brake. */
	const val HEIGHT_BLOCKS = 3.0
	/** So many blocks more to a goal that only a long way around leads to from the landing beside it ([Warp.leadsAround]). */
	const val AROUND_BLOCKS = 300.0
	/** The unseen way from a landing is guessed this much longer, against wrong warps: three of four are shorter. */
	const val ONWARD_FACTOR = 1.4

	/** A destination with the time of the warp itself and of the way from its landing to the goal. */
	class Candidate(val warp: Warp, val warpTicks: Double, val onwardTicks: Double) {
		val ticks: Double get() = warpTicks + onwardTicks
	}

	/** The [chosen] one, or null to walk, and all numbers behind it for the status. */
	class Decision(val chosen: Candidate?, val wayTicks: Double, val candidates: List<Candidate>, val why: String) {
		override fun toString(): String = buildString {
			append("way ").append(ticks(wayTicks)).append(": ").append(why)
			for (candidate in candidates.take(SHOWN)) {
				append("; ").append(candidate.warp.id).append(' ').append(ticks(candidate.warpTicks)).append('+').append(ticks(candidate.onwardTicks))
			}
		}
	}

	/** The way to a goal [flat] blocks away across and [height] up or down, without a map. */
	fun estimate(flat: Double, height: Double, ticksPerBlock: Double): Double = (flat + HEIGHT_BLOCKS * abs(height)) * ticksPerBlock

	/** Whether taking [ticks] instead of [wayTicks] is worth a warp. */
	fun pays(wayTicks: Double, ticks: Double): Boolean {
		val saved = wayTicks - ticks
		return wayTicks >= MIN_WAY_TICKS && saved >= MIN_SAVED_TICKS && saved >= MIN_SAVED_SHARE * wayTicks
	}

	/** The quickest of [candidates], if it is worth it. */
	fun choose(wayTicks: Double, candidates: List<Candidate>): Decision {
		val sorted = candidates.sortedBy { it.ticks }
		val best = sorted.firstOrNull()
		val why = when {
			wayTicks < MIN_WAY_TICKS -> "walk, too short for a warp"
			best == null -> "walk, no usable warp here"
			wayTicks.isInfinite() -> "/warp ${best.warp.id}, no way on foot leads there"
			!pays(wayTicks, best.ticks) -> "walk, ${best.warp.id} saves only ${ticks(wayTicks - best.ticks)}"
			else -> "/warp ${best.warp.id} saves ${ticks(wayTicks - best.ticks)}"
		}
		return Decision(best?.takeIf { pays(wayTicks, it.ticks) }, wayTicks, sorted, why)
	}

	/** Stuck for good: the one with the shortest way to the goal, whatever it saves. */
	fun shortest(candidates: List<Candidate>): Candidate? = candidates.minByOrNull { it.onwardTicks }

	private fun ticks(value: Double): String = if (value.isInfinite()) "none" else String.format(Locale.ROOT, "%.0ft", value)

	private const val SHOWN = 4
}
