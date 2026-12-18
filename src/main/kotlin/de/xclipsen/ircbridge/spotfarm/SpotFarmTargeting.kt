package de.xclipsen.ircbridge.spotfarm

import java.util.Locale

/** One matched mob as the target choice sees it. [distance]: blocks from the player's eyes to the mob's box. */
data class SpotFarmCandidate(
	val id: Int,
	val label: String,
	val priority: Int,
	val x: Double,
	val y: Double,
	val z: Double,
	val distance: Double,
	val healthFraction: Double?,
	/** Feet inside the farm area. */
	val inArea: Boolean,
	/** Feet inside the farm area grown by the chase margin (a target the bot already fights may step out a little). */
	val inChaseArea: Boolean,
	/** Another real player is fighting it ([SpotFarmContest]). */
	val contested: Boolean = false,
	/** Blocks of walking until it is in reach, from the path times ([SpotFarmPathTimes]); null: [distance] decides. */
	val travelBlocks: Double? = null,
	/** Matching mobs close beside it ([SpotFarmCleave.BONUS_RADIUS]): one hit with Cleave reaches them too. */
	val cleaveNeighbours: Int = 0,
	/** A hit of ours on it awaits its answer ([SpotFarmPendingHits]): the bot has turned to the next mob. */
	val pendingHit: Boolean = false,
)

/**
 * The target choice. The current target is finished first: it stays the target while it is eligible (inside the area
 * grown by the chase margin, not taken by another player, not blacklisted), whatever else appears. Only without one
 * the best matched mob inside the area is chosen by priority, then the walking time to its reach (the path times,
 * else the straight distance), with small bonuses for low health and for Cleave neighbours. A look-ahead chain
 * ([SpotFarmChain]) names its first mob when it has one: it is taken while it is eligible and of the highest eligible
 * priority. A mob with a pending hit of ours is not chosen again until its answer came. Pure.
 */
object SpotFarmTargeting {
	/** Score points per priority step: one step outweighs [PRIORITY_WEIGHT] blocks of distance. */
	const val PRIORITY_WEIGHT = 50.0
	/** Bonus in blocks for an empty health bar (scaled down linearly to 0 at half health). */
	const val LOW_HEALTH_BONUS = 3.0
	class Choice(val candidate: SpotFarmCandidate, val score: Double, val why: String)

	/** Why [candidate] cannot be chosen now, or null when it can. */
	fun exclusion(candidate: SpotFarmCandidate, currentId: Int?, blacklisted: Boolean, skipContested: Boolean): String? = when {
		blacklisted -> "blacklisted after failed attempts"
		skipContested && candidate.contested -> "another player is fighting it"
		candidate.id == currentId && candidate.inChaseArea -> null
		!candidate.inArea -> "outside the farm area"
		candidate.pendingHit && candidate.id != currentId -> "our hit on it is pending"
		else -> null
	}

	/** Score of an eligible [candidate]; higher is better. */
	fun score(candidate: SpotFarmCandidate): Double {
		val health = candidate.healthFraction
		val lowHealth = if (health == null) 0.0 else ((0.5 - health) / 0.5).coerceIn(0.0, 1.0) * LOW_HEALTH_BONUS
		return candidate.priority * PRIORITY_WEIGHT - (candidate.travelBlocks ?: candidate.distance) + lowHealth +
			SpotFarmCleave.bonus(candidate.cleaveNeighbours)
	}

	/**
	 * The current target while it is eligible, else the chain's first mob ([chainFirst]) while it is eligible and of the
	 * highest eligible priority, else the best eligible candidate, or null. [isBlacklisted] answers per entity id.
	 */
	fun choose(
		candidates: List<SpotFarmCandidate>,
		currentId: Int?,
		skipContested: Boolean,
		isBlacklisted: (Int) -> Boolean,
		chainFirst: Int? = null,
	): Choice? {
		val current = candidates.firstOrNull { it.id == currentId }
		if (current != null && exclusion(current, currentId, isBlacklisted(current.id), skipContested) == null) {
			return Choice(current, score(current), "finishing the current kill")
		}
		var best: SpotFarmCandidate? = null
		var bestScore = Double.NEGATIVE_INFINITY
		var chained: SpotFarmCandidate? = null
		var topPriority = Int.MIN_VALUE
		for (candidate in candidates) {
			if (exclusion(candidate, currentId, isBlacklisted(candidate.id), skipContested) != null) continue
			if (candidate.id == chainFirst) chained = candidate
			if (candidate.priority > topPriority) topPriority = candidate.priority
			val score = score(candidate)
			if (score > bestScore) {
				best = candidate
				bestScore = score
			}
		}
		val chosen = chained?.takeIf { it.priority == topPriority } ?: best ?: return null
		val why = buildList {
			if (chosen === chained) add("first of the chain")
			add("priority ${chosen.priority}")
			add(String.format(Locale.ROOT, "%.1f blocks", chosen.distance))
			chosen.travelBlocks?.let { add(String.format(Locale.ROOT, "%.1f to walk", it)) }
			chosen.healthFraction?.let { add("${(it * 100).toInt()}% health") }
			if (chosen.cleaveNeighbours > 0) add("${chosen.cleaveNeighbours} beside it")
		}.joinToString(", ")
		return Choice(chosen, score(chosen), why)
	}
}

/**
 * Targets the bot failed to reach or hit: after [maxFailures] failures within [windowMs] a mob is skipped for
 * [blacklistMs]. Keyed by entity id; the bot clears it on stop and world change. Pure (time is passed in).
 */
class SpotFarmBlacklist(
	private val maxFailures: Int = 3,
	private val windowMs: Long = 20_000L,
	private val blacklistMs: Long = 30_000L,
) {
	private class Entry(var failures: Int, var firstMs: Long, var untilMs: Long)

	private val entries = HashMap<Int, Entry>()

	/** Records one failure; true when the mob is blacklisted now. */
	fun fail(id: Int, nowMs: Long): Boolean {
		val entry = entries.getOrPut(id) { Entry(0, nowMs, 0L) }
		if (nowMs - entry.firstMs > windowMs) {
			entry.failures = 0
			entry.firstMs = nowMs
		}
		entry.failures++
		if (entry.failures >= maxFailures) {
			entry.untilMs = nowMs + blacklistMs
			entry.failures = 0
			entry.firstMs = nowMs
			return true
		}
		return false
	}

	fun isBlacklisted(id: Int, nowMs: Long): Boolean = (entries[id]?.untilMs ?: 0L) > nowMs

	/** Forgets mobs whose blacklist and failure window are over. */
	fun prune(nowMs: Long) {
		entries.values.removeIf { it.untilMs <= nowMs && nowMs - it.firstMs > windowMs }
	}

	fun size(nowMs: Long): Int = entries.count { it.value.untilMs > nowMs }

	fun clear() = entries.clear()
}

/**
 * Whether another real player is fighting a mob. Evidence, any of: a player within [SWING_RANGE] swings while facing the
 * mob (within [FACING_DEGREES]); the mob takes damage that is not ours (no click of ours on it within [OWN_HIT_WINDOW_MS])
 * while a player is within [DAMAGE_RANGE]; a player stands within [CLOSE_RANGE] facing it closely ([CLOSE_FACING_DEGREES]).
 * A mob stays contested for [MEMORY_MS] after the last evidence. Pure (time is passed in).
 */
class SpotFarmContest {
	/** A real player near the mob: [distance] in blocks, [facingDegrees] between their look and the mob, [swinging] their arm. */
	data class PlayerView(val distance: Double, val facingDegrees: Double, val swinging: Boolean)

	private val lastEvidence = HashMap<Int, Long>()

	/**
	 * Records one sample of mob [id]; true when it is contested now. A mob that is [ours] (within the Cleave zone of our
	 * latest hit, [SpotFarmCleave]) gives no evidence: its damage is ours, whoever stands beside it.
	 */
	fun observe(id: Int, nowMs: Long, hurtNow: Boolean, msSinceOurHit: Long, players: List<PlayerView>, ours: Boolean = false): Boolean {
		if (!ours && evidence(hurtNow, msSinceOurHit, players)) lastEvidence[id] = nowMs
		return isContested(id, nowMs)
	}

	fun isContested(id: Int, nowMs: Long): Boolean = lastEvidence[id]?.let { nowMs - it <= MEMORY_MS } == true

	fun prune(nowMs: Long) {
		lastEvidence.values.removeIf { nowMs - it > MEMORY_MS }
	}

	fun clear() = lastEvidence.clear()

	companion object {
		const val SWING_RANGE = 5.0
		const val FACING_DEGREES = 30.0
		const val DAMAGE_RANGE = 8.0
		const val OWN_HIT_WINDOW_MS = 700L
		const val CLOSE_RANGE = 3.0
		const val CLOSE_FACING_DEGREES = 20.0
		const val MEMORY_MS = 5_000L

		/** Whether one sample is evidence of another player's fight (see [SpotFarmContest]). */
		fun evidence(hurtNow: Boolean, msSinceOurHit: Long, players: List<PlayerView>): Boolean {
			if (players.any { it.swinging && it.distance <= SWING_RANGE && it.facingDegrees <= FACING_DEGREES }) return true
			if (hurtNow && msSinceOurHit > OWN_HIT_WINDOW_MS && players.any { it.distance <= DAMAGE_RANGE }) return true
			return players.any { it.distance <= CLOSE_RANGE && it.facingDegrees <= CLOSE_FACING_DEGREES }
		}
	}
}
