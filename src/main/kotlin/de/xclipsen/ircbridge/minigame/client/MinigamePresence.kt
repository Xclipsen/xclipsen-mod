package de.xclipsen.ircbridge.minigame.client

/**
 * Decides when the client counts as away from the game: no world loaded (title screen, server list, disconnected)
 * for [delayMillis], with no minigame screen open and no running online match. While away the controller stops
 * online play (the backend then shows the player offline, closes their lobby and ends their pending invites), so
 * nobody can start a match the player cannot see. The delay keeps short gaps without a world (server switches,
 * reconfiguration) from flapping the connection. The client starts away and connects once a world is loaded.
 * Pure and not thread-safe; owned by the client thread.
 */
class AwayTracker(private val delayMillis: Long = DELAY_MILLIS) {
	var away: Boolean = true
		private set

	private var idleSince: Long? = null

	/** [busy]: a minigame screen is open or an online match is running. Returns true when [away] changed. */
	fun update(inWorld: Boolean, busy: Boolean, nowMillis: Long): Boolean {
		if (inWorld || busy) {
			idleSince = null
			if (!away) return false
			away = false
			return true
		}
		val since = idleSince ?: nowMillis.also { idleSince = it }
		if (away || nowMillis - since < delayMillis) return false
		away = true
		return true
	}

	companion object {
		const val DELAY_MILLIS = 10_000L
	}
}

/**
 * How an online match that just started (or the next round of a rematch) reaches the player. A screen only opens by
 * itself where it interrupts nothing: over a minigame screen, over an idle menu while no world is loaded, or right
 * after the player joined a lobby or accepted an invite. During gameplay it is announced instead (chat with
 * `[Open]`, a toast and a sound), so a match a friend starts minutes later never takes the controls mid-fight.
 */
object MatchStartPolicy {
	enum class ScreenKind {
		/** Gameplay, no screen open. */
		NONE,
		MINIGAME,
		/** Title screen or server list: nothing to interrupt. */
		IDLE_MENU,
		OTHER,
	}

	enum class Action {
		/** Switch to the match screen. */
		OPEN,

		/** Chat line with `[Open]`, toast and sound; no screen change. */
		ANNOUNCE,

		/** No world and a busy screen (connecting, loading): show a toast now and present once possible. */
		DEFER,
	}

	/**
	 * [userStarted]: the player joined a lobby or accepted an invite a moment ago and waits for the match.
	 * [afterLeave]: the opponent accepted a rematch just as the player left the previous round. That round is never
	 * opened by itself (the player just left it), but it is announced wherever the player can hear of it, the title
	 * screen included, so it cannot run out unnoticed; only a busy screen without a world (connecting) defers it.
	 */
	fun decide(screen: ScreenKind, inWorld: Boolean, userStarted: Boolean, afterLeave: Boolean = false): Action = when {
		afterLeave -> if (inWorld || screen == ScreenKind.MINIGAME || screen == ScreenKind.IDLE_MENU) Action.ANNOUNCE else Action.DEFER
		screen == ScreenKind.MINIGAME -> Action.OPEN
		!inWorld -> if (screen == ScreenKind.IDLE_MENU) Action.OPEN else Action.DEFER
		screen == ScreenKind.NONE && userStarted -> Action.OPEN
		else -> Action.ANNOUNCE
	}

	/** How long after joining a lobby or accepting an invite the match screen may still open over gameplay. */
	const val USER_START_WINDOW_MILLIS = 15_000L

	/**
	 * How long a rematch round the player left before hearing of it is held back before it is announced: the
	 * player's close of the previous round reaches the backend after the round started, and the backend then
	 * cancels the round (reason `left`, docs section 4.7), usually within a moment.
	 */
	const val LEAVE_RACE_GRACE_MILLIS = 3_000L
}

/**
 * Chat lines produced while no world is loaded, when chat cannot show them. The newest [capacity] wait for the next
 * world; a line older than [maxAgeMillis] is dropped, and so is one whose producer returns null at delivery because
 * it no longer applies (an invite answered meanwhile, a match that is over). Producers run at delivery, so a line can
 * describe the state at that time. Pure and not thread-safe; owned by the client thread.
 */
class PendingNotices<T : Any>(private val capacity: Int = CAPACITY, private val maxAgeMillis: Long = MAX_AGE_MILLIS) {
	private class Entry<T : Any>(val atMillis: Long, val produce: () -> T?)

	private val entries = ArrayDeque<Entry<T>>()

	val size: Int get() = entries.size

	fun add(nowMillis: Long, produce: () -> T?) {
		if (capacity <= 0) return
		while (entries.size >= capacity) entries.removeFirst()
		entries.addLast(Entry(nowMillis, produce))
	}

	/** Empties the queue and returns the lines still worth showing, oldest first. */
	fun drain(nowMillis: Long): List<T> {
		if (entries.isEmpty()) return emptyList()
		val taken = entries.toList()
		entries.clear()
		return taken.filter { nowMillis - it.atMillis <= maxAgeMillis }.mapNotNull { it.produce() }
	}

	fun clear() = entries.clear()

	companion object {
		const val CAPACITY = 8
		const val MAX_AGE_MILLIS = 5 * 60_000L
	}
}

/** When the client drops a pending invite whose expiry passed (backend `invites.js` expires it in a 1 s tick). */
object InviteExpiry {
	/**
	 * Outgoing invites wait this long past their expiry, so the backend's own `invite.updated` (accepted, declined or
	 * expired) normally decides the message; the sweep only covers a missing event, e.g. while offline.
	 */
	const val OUTGOING_GRACE_MILLIS = 2_500L

	/** Incoming invites go at once, so the player cannot accept one the backend is about to expire. */
	fun isExpired(expiresAtLocal: Long, outgoing: Boolean, nowMillis: Long): Boolean =
		expiresAtLocal + (if (outgoing) OUTGOING_GRACE_MILLIS else 0L) <= nowMillis
}
