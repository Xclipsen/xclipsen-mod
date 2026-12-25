package de.xclipsen.ircbridge.automation.travel

import java.util.Locale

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
	/** Ways bend: this much longer than the straight line. The unseen one from a landing is guessed longer, against wrong warps. */
	const val WAY_DETOUR = 1.25
	const val ONWARD_DETOUR = 1.6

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

	/** The way to a goal [blocks] away in a straight line, without a map. */
	fun estimateWay(blocks: Double, ticksPerBlock: Double): Double = blocks * WAY_DETOUR * ticksPerBlock

	/** The way from a landing to a goal [blocks] away from it in a straight line, without a map. */
	fun estimateOnward(blocks: Double, ticksPerBlock: Double): Double = blocks * ONWARD_DETOUR * ticksPerBlock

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
			!pays(wayTicks, best.ticks) -> "walk, ${best.warp.id} saves only ${ticks(wayTicks - best.ticks)}"
			else -> "/warp ${best.warp.id} saves ${ticks(wayTicks - best.ticks)}"
		}
		return Decision(best?.takeIf { pays(wayTicks, it.ticks) }, wayTicks, sorted, why)
	}

	/** Stuck for good: the one with the shortest way to the goal, whatever it saves. */
	fun shortest(candidates: List<Candidate>): Candidate? = candidates.minByOrNull { it.onwardTicks }

	private fun ticks(value: Double): String = String.format(Locale.ROOT, "%.0ft", value)

	private const val SHOWN = 4
}
