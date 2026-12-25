package de.xclipsen.ircbridge.autominer

import de.xclipsen.ircbridge.CommissionTracker

/**
 * The commission the Auto Miner's Commissions preset works on, from the [CommissionTracker]'s list (no parsing of its
 * own). la's rule: among the open mining commissions that count here and whose ore is in reach, the most advanced one
 * (highest progress); when it is done the next one. The Commission Macro orders by the fastest instead (la 2026-12-20:
 * the least estimated ticks left, [choose]'s `ticksLeft`). Pure, unit-tested; the bot passes the families in reach.
 */
internal object AutoMinerCommissions {
	sealed interface Choice {
		/** Mine [commission]'s ore ([CommissionTracker.Commission.family]). */
		data class Work(val commission: CommissionTracker.Commission) : Choice {
			val family: String get() = commission.family!!
		}

		/**
		 * Mining commissions are open, but none has its ore in reach, or they count only in another zone or where
		 * their ore grows elsewhere: wait with the mouse free (the player walks there, ores regenerate).
		 */
		data class Wait(val open: List<CommissionTracker.Commission>) : Choice

		/** Nothing to work on: stop with [reason]. */
		data class Stop(val reason: String) : Choice
	}

	/**
	 * The open mining commissions that count in [zone] (zone commissions only there), whose ore [usable] accepts (one
	 * that exists where the player mines), in the tracker's order.
	 */
	fun workable(commissions: List<CommissionTracker.Commission>, zone: String, usable: (String) -> Boolean): List<CommissionTracker.Commission> =
		commissions.filter { commission ->
			val family = commission.family
			family != null && !isDone(commission) && usable(family) && CommissionTracker.countsIn(commission, zone)
		}

	/**
	 * What to work on: the most advanced of the [workable] commissions whose family is in [inReach] ([current], the one
	 * being worked on, wins a tie); when none has its ore in reach and the bot may walk (Walk to Ore, [walkable] set),
	 * the most advanced open one whose ore [walkable] accepts (one the walker found a spot for lately); else
	 * [Choice.Wait], also when the open ones count only elsewhere ([elsewhere]); [Choice.Stop] when no mining commission
	 * is open at all ([ALL_DONE] when every mining commission is done, else [NONE_HERE]). With [ticksLeft] the fastest
	 * comes first instead of the most advanced: the fewest estimated ticks left (unknown estimates last, by progress).
	 */
	fun choose(
		commissions: List<CommissionTracker.Commission>,
		zone: String,
		usable: (String) -> Boolean,
		inReach: Set<String>,
		current: String? = null,
		walkable: ((String) -> Boolean)? = null,
		ticksLeft: ((CommissionTracker.Commission) -> Double?)? = null,
	): Choice {
		val open = workable(commissions, zone, usable)
		if (open.isEmpty()) {
			val away = elsewhere(commissions)
			return if (away.isNotEmpty()) Choice.Wait(away) else Choice.Stop(emptyReason(commissions))
		}
		val pick: (List<CommissionTracker.Commission>) -> CommissionTracker.Commission? =
			if (ticksLeft == null) { candidates -> mostAdvanced(candidates, current) } else { candidates -> fastest(candidates, current, ticksLeft) }
		val best = pick(open.filter { it.family in inReach })
			?: walkable?.let { accepts -> pick(open.filter { accepts(it.family!!) }) }
		return best?.let { Choice.Work(it) } ?: Choice.Wait(open)
	}

	/**
	 * The fewest [ticksLeft] among [candidates]; [current] keeps its place within [FASTEST_TIE] of the best (no flipping
	 * between two nearly equal ones); without an estimate a commission comes after every estimated one, by progress.
	 */
	private fun fastest(
		candidates: List<CommissionTracker.Commission>,
		current: String?,
		ticksLeft: (CommissionTracker.Commission) -> Double?,
	): CommissionTracker.Commission? {
		val estimated = candidates.mapNotNull { commission -> ticksLeft(commission)?.takeIf { it.isFinite() }?.let { commission to it } }
		if (estimated.isEmpty()) return mostAdvanced(candidates, current)
		val (best, bestTicks) = estimated.minBy { it.second }
		val kept = estimated.firstOrNull { it.first.name.equals(current, ignoreCase = true) }
		return if (kept != null && kept.second <= bestTicks * (1.0 + FASTEST_TIE)) kept.first else best
	}

	/** How much slower than the fastest the commission being worked on may be and still be kept. */
	private const val FASTEST_TIE = 0.1

	private fun mostAdvanced(candidates: List<CommissionTracker.Commission>, current: String?): CommissionTracker.Commission? {
		var best: CommissionTracker.Commission? = null
		for (commission in candidates) {
			val leader = best
			if (leader == null || commission.percent > leader.percent ||
				(commission.percent == leader.percent && commission.name.equals(current, ignoreCase = true))
			) {
				best = commission
			}
		}
		return best
	}

	/**
	 * Why nothing can be worked on ([ALL_DONE] or [NONE_HERE]), or null while a [workable] commission is open or one
	 * counts [elsewhere] (the run waits there for the player to walk).
	 */
	fun stopReason(commissions: List<CommissionTracker.Commission>, zone: String, usable: (String) -> Boolean): String? =
		if (workable(commissions, zone, usable).isNotEmpty() || elsewhere(commissions).isNotEmpty()) null else emptyReason(commissions)

	/** Open mining commissions that are not [workable] here: another zone, or their ore grows elsewhere. */
	private fun elsewhere(commissions: List<CommissionTracker.Commission>): List<CommissionTracker.Commission> =
		commissions.filter { it.family != null && !isDone(it) }

	private fun emptyReason(commissions: List<CommissionTracker.Commission>): String {
		val mining = commissions.filter { it.family != null }
		return if (mining.isNotEmpty() && mining.all(::isDone)) ALL_DONE else NONE_HERE
	}

	/**
	 * Why a Pickobulus throw that breaks [targetBlocks] blocks of [commission]'s ore would be wasted, or null when it is
	 * worth it: the commission must still need at least that many (each block counts at least one), so no part of the
	 * throw lands past its end and the ability is kept for the next commission. With the amount unknown, from
	 * [PICKOBULUS_HOLD_PERCENT] on.
	 */
	fun pickobulusWaste(commission: CommissionTracker.Commission, targetBlocks: Int): String? {
		val left = commission.left
		return when {
			left != null && left < targetBlocks -> "${commission.name} needs only $left more, the throw breaks $targetBlocks"
			left == null && commission.percent >= PICKOBULUS_HOLD_PERCENT ->
				String.format(java.util.Locale.ROOT, "%s is at %.0f %%", commission.name, commission.percent)
			else -> null
		}
	}

	/** The tab list's DONE, the chat's completion or a full bar. */
	fun isDone(commission: CommissionTracker.Commission): Boolean = commission.done || commission.percent >= FULL_PERCENT

	/** Stop reasons, also the start blockers (the chat line reads "stopped: <reason>." or "can't start: <reason>."). */
	const val ALL_DONE = "all mining commissions are done: claim them in /commissions"
	const val NONE_HERE = "no mining commission to work on here"
	private const val FULL_PERCENT = 100.0
	/** Without a known amount, no Pickobulus onto a commission this far along. */
	const val PICKOBULUS_HOLD_PERCENT = 90.0
}
