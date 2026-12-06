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

	/** [userStarted]: the player joined a lobby or accepted an invite a moment ago and waits for the match. */
	fun decide(screen: ScreenKind, inWorld: Boolean, userStarted: Boolean): Action = when {
		screen == ScreenKind.MINIGAME -> Action.OPEN
		!inWorld -> if (screen == ScreenKind.IDLE_MENU) Action.OPEN else Action.DEFER
		screen == ScreenKind.NONE && userStarted -> Action.OPEN
		else -> Action.ANNOUNCE
	}

	/** How long after joining a lobby or accepting an invite the match screen may still open over gameplay. */
	const val USER_START_WINDOW_MILLIS = 15_000L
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
