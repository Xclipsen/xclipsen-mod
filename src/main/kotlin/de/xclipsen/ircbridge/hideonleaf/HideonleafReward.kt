package de.xclipsen.ircbridge.hideonleaf

import java.util.UUID

/**
 * The shard of a won fight arrives as a separate "You caught … Hideonleaf Shard" chat line, sometimes seconds after the
 * fight ended. The bot may move on to another visible Hideonleaf meanwhile, but must not leave the lobby before it:
 * every kill opens a pending reward with its own deadline ([onKill]), the shard line closes the oldest one
 * ([onCaught]), and a lobby hop waits until [mayLeave]. A shard line that arrives just before its kill is registered
 * (the win and the shard in the same tick) closes that kill right away. Pure timing; the caller passes the clock.
 */
internal class HideonleafRewardGate {
	class Pending(val id: UUID, val spot: Long, val killMs: Long, val deadlineMs: Long, val won: Boolean)

	private val pending = ArrayDeque<Pending>()
	private var unmatchedCaughtMs = NONE

	/** A reward is still outstanding (expired ones included until [expire] drops them). */
	val outstanding: Boolean
		get() = pending.isNotEmpty()

	/**
	 * A kill of [id] (at [spot]) at [nowMs]; [won] false marks a fight that only plausibly was ours (the shulker
	 * vanished); [caught]: the caller already saw this fight's shard line. Returns true when its reward is now pending,
	 * false when a shard line already arrived for it.
	 */
	fun onKill(id: UUID, spot: Long, nowMs: Long, timeoutMs: Long = TIMEOUT_MS, won: Boolean = true, caught: Boolean = false): Boolean {
		val caughtFirst = caught || (unmatchedCaughtMs != NONE && nowMs - unmatchedCaughtMs in 0..MESSAGE_FIRST_WINDOW_MS)
		unmatchedCaughtMs = NONE
		pending.removeAll { it.id == id }
		if (caughtFirst) return false
		pending.addLast(Pending(id, spot, nowMs, nowMs + timeoutMs, won))
		return true
	}

	/**
	 * A shard line at [nowMs]: closes the oldest pending reward and returns it (its delay is `nowMs - killMs`), or
	 * remembers the line for a kill registered within [MESSAGE_FIRST_WINDOW_MS] and returns null.
	 */
	fun onCaught(nowMs: Long): Pending? {
		val first = pending.removeFirstOrNull()
		if (first == null) unmatchedCaughtMs = nowMs
		return first
	}

	/** Drops and returns the pending rewards whose deadline has passed at [nowMs]. */
	fun expire(nowMs: Long): List<Pending> {
		if (pending.none { it.deadlineMs <= nowMs }) return emptyList()
		val expired = pending.filter { it.deadlineMs <= nowMs }
		pending.removeAll { it.deadlineMs <= nowMs }
		return expired
	}

	/** True when no reward is pending at [nowMs] (expired ones do not hold the lobby). */
	fun mayLeave(nowMs: Long): Boolean = pending.none { it.deadlineMs > nowMs }

	/** Milliseconds until the last pending deadline, 0 when none. */
	fun remainingMs(nowMs: Long): Long = (pending.maxOfOrNull { it.deadlineMs } ?: nowMs).minus(nowMs).coerceAtLeast(0L)

	fun reset() {
		pending.clear()
		unmatchedCaughtMs = NONE
	}

	companion object {
		/** How long a won fight holds the lobby for its shard line. */
		const val TIMEOUT_MS = 4_500L
		/** A vanished shulker that plausibly was ours holds it shorter. */
		const val VANISH_TIMEOUT_MS = 2_500L
		/** A shard line this shortly before a kill belongs to it (both arrive in one tick; the kill is handled next tick). */
		const val MESSAGE_FIRST_WINDOW_MS = 3_000L
		private const val NONE = Long.MIN_VALUE
	}
}

/**
 * Hideonleaf fight chat lines, matched anchored on the plain text (formatting stripped) like the shard tracker's
 * patterns, so player, party or guild chat quoting them ("Name: Hideonleaf lost the fight...") never counts.
 */
internal object HideonleafFightMessages {
	enum class Kind { WIN, RETURN, CAUGHT }

	private val WIN = Regex("^Hideonleaf lost the fight\\b.*$")
	private val RETURN = Regex("^Hideonleaf throws the bullet back\\b.*$")
	private val CAUGHT = Regex("^You caught (?:x\\d+ |an? )?Hideonleaf Shards?!?$")
	private val FORMATTING = Regex("§.")
	private val WHITESPACE = Regex("\\s+")

	fun parse(raw: String): Kind? {
		val text = FORMATTING.replace(raw, "").replace(WHITESPACE, " ").trim()
		if (!text.contains("Hideonleaf")) return null
		return when {
			WIN.matches(text) -> Kind.WIN
			RETURN.matches(text) -> Kind.RETURN
			CAUGHT.matches(text) -> Kind.CAUGHT
			else -> null
		}
	}
}
