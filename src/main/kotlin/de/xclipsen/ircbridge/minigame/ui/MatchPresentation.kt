package de.xclipsen.ircbridge.minigame.ui

import de.xclipsen.ircbridge.minigame.client.MatchMode
import de.xclipsen.ircbridge.minigame.client.MatchPlayer
import de.xclipsen.ircbridge.minigame.client.MatchResult
import de.xclipsen.ircbridge.minigame.client.MatchSnapshot
import de.xclipsen.ircbridge.minigame.client.MatchStatus
import de.xclipsen.ircbridge.minigame.client.MinigameSounds
import de.xclipsen.ircbridge.minigame.client.SeatOutcome

/**
 * The words and cues of the match screen, derived from snapshots only. Kept free of rendering so the wording
 * is unit tested and every screen (match screen, HUD, hub banner) describes a match the same way.
 */
object MatchPresentation {
	enum class Tone { ACTIVE, WAITING, SUCCESS, FAILURE, NEUTRAL }

	/** [note] is a muted remark drawn after [text], e.g. "Unrated" after an online result or why a match was cancelled. */
	data class Line(val text: String, val tone: Tone, val note: String? = null)

	enum class RematchState(val label: String, val enabled: Boolean, val highlighted: Boolean) {
		PLAY_AGAIN("Play again", true, true),
		REQUEST("Rematch", true, false),
		ACCEPT("Accept rematch", true, true),
		WAITING("Waiting…", false, false),
		UNAVAILABLE("Rematch", false, false),
	}

	/** What a press of Resign does during a game; see [resignPress]. */
	enum class ResignPress { ARM, CONFIRM, IGNORE }

	const val COMPUTER_NAME = "Computer"

	const val UNRATED = "Unrated"

	/** How long an armed Resign ("Confirm?") waits for the confirming press. */
	const val RESIGN_CONFIRM_MILLIS = 3_000L

	/** A confirming press sooner than this after arming is ignored: a double-tap or a held key is not a decision. */
	const val RESIGN_MIN_GAP_MILLIS = 400L

	fun opponentName(snapshot: MatchSnapshot): String = snapshot.opponent?.name?.takeIf { it.isNotBlank() } ?: "Opponent"

	/** "vs Computer · Hard · Game 2" or "vs Steve (web) · Game 2". */
	fun subtitle(snapshot: MatchSnapshot): String = buildString {
		append("vs ").append(opponentName(snapshot))
		if (snapshot.opponent?.kind == MatchPlayer.KIND_WEB) append(" (web)")
		snapshot.difficulty?.let { append(" · ").append(it.label) }
		if (snapshot.round > 1) append(" · Game ").append(snapshot.round)
	}

	/**
	 * The status line under the board. [hint] is the board's instruction for the local player, [thinkingDots] the
	 * animation step (0..3) of the computer's "Thinking" text.
	 */
	fun status(snapshot: MatchSnapshot, hint: String?, thinkingDots: Int = 3): Line {
		val opponent = opponentName(snapshot)
		return when (snapshot.status) {
			MatchStatus.CANCELLED -> Line("Match cancelled", Tone.NEUTRAL, cancelNote(snapshot))
			MatchStatus.FINISHED -> result(snapshot).copy(note = ratingNote(snapshot))
			MatchStatus.ACTIVE -> when {
				snapshot.pendingAction != null -> Line("Sending your move…", Tone.WAITING)
				snapshot.thinking -> Line("$opponent is thinking" + ".".repeat(thinkingDots.coerceIn(0, 3)), Tone.WAITING)
				snapshot.isMyTurn -> Line(if (hint.isNullOrBlank()) "Your turn" else "Your turn · $hint", Tone.ACTIVE)
				snapshot.opponentSeat in snapshot.actors -> Line("Waiting for $opponent…", Tone.WAITING)
				else -> Line("Waiting…", Tone.WAITING)
			}
		}
	}

	/** Headline and reason of a finished match from the local player's view, e.g. "You won · Steve resigned". */
	fun result(snapshot: MatchSnapshot): Line {
		val outcome = snapshot.myOutcome ?: return Line("Game over", Tone.NEUTRAL)
		val reason = snapshot.result?.reason
		val opponent = opponentName(snapshot)
		val detail = when (outcome) {
			SeatOutcome.WON -> when (reason) {
				MatchResult.REASON_RESIGN -> "$opponent resigned"
				MatchResult.REASON_TIMEOUT -> "$opponent ran out of time"
				MatchResult.REASON_DISCONNECT -> "$opponent left the match"
				else -> null
			}
			SeatOutcome.LOST -> when (reason) {
				MatchResult.REASON_RESIGN -> "You resigned"
				MatchResult.REASON_TIMEOUT -> "Your time ran out"
				MatchResult.REASON_DISCONNECT -> "You were away too long"
				else -> null
			}
			SeatOutcome.DRAW -> if (reason == MatchResult.REASON_TIMEOUT) "Both ran out of time" else null
		}
		val headline = when (outcome) {
			SeatOutcome.WON -> "You won!"
			SeatOutcome.LOST -> "You lost"
			SeatOutcome.DRAW -> "Draw"
		}
		val tone = when (outcome) {
			SeatOutcome.WON -> Tone.SUCCESS
			SeatOutcome.LOST -> Tone.FAILURE
			SeatOutcome.DRAW -> Tone.NEUTRAL
		}
		return Line(if (detail == null) headline else "$headline · $detail", tone)
	}

	/**
	 * "Unrated" when a finished online match did not count for stats and rating (an aborted game, a web guest, …);
	 * null for rated matches, games against the computer and cancelled matches (which never count).
	 */
	fun ratingNote(snapshot: MatchSnapshot): String? =
		UNRATED.takeIf { snapshot.mode == MatchMode.ONLINE && snapshot.status == MatchStatus.FINISHED && snapshot.result?.rated == false }

	/**
	 * Why the backend cancelled an online match, which the controller only says in chat while no minigame screen is
	 * open: the opponent left just as the rematch started (the leaver needs no note), or both players were away. Null
	 * otherwise; a local cancel has no result and shows its own notice.
	 */
	fun cancelNote(snapshot: MatchSnapshot): String? = when {
		snapshot.mode != MatchMode.ONLINE || snapshot.status != MatchStatus.CANCELLED -> null
		snapshot.result?.reason == MatchResult.REASON_LEFT -> "${opponentName(snapshot)} left".takeIf { snapshot.opponentLeft }
		snapshot.result?.reason == MatchResult.REASON_DISCONNECT -> "Both players were away"
		else -> null
	}

	fun rematchState(snapshot: MatchSnapshot): RematchState = when {
		snapshot.status == MatchStatus.ACTIVE || snapshot.status == MatchStatus.CANCELLED -> RematchState.UNAVAILABLE
		snapshot.mode == MatchMode.COMPUTER -> RematchState.PLAY_AGAIN
		snapshot.opponentLeft -> RematchState.UNAVAILABLE
		snapshot.rematchRequestedByMe -> RematchState.WAITING
		snapshot.rematchRequestedByOpponent -> RematchState.ACCEPT
		else -> RematchState.REQUEST
	}

	/** A footer hint about the opponent (offline countdown, rematch request), or null. */
	fun opponentNote(snapshot: MatchSnapshot, nowMillis: Long): String? {
		val opponent = opponentName(snapshot)
		if (snapshot.mode != MatchMode.ONLINE) return null
		if (snapshot.status == MatchStatus.ACTIVE && snapshot.opponent?.online == false) {
			val deadline = snapshot.reconnectDeadlineMillis
			return if (deadline != null) "$opponent is offline · forfeits in ${clock(deadline - nowMillis)}" else "$opponent is offline"
		}
		if (snapshot.status == MatchStatus.FINISHED) {
			if (snapshot.rematchExpired) return if (snapshot.rematchVotes.isEmpty()) "This match expired" else "The rematch offer expired"
			if (snapshot.opponentLeft) return "$opponent left the match"
			if (snapshot.rematchRequestedByOpponent && !snapshot.rematchRequestedByMe) return "$opponent wants a rematch"
			if (snapshot.rematchRequestedByMe) return "Waiting for $opponent to accept the rematch"
		}
		return null
	}

	/** One-line summary for the HUD and the hub banner, e.g. "Connect Four vs Steve — your turn 0:42". */
	fun summary(gameName: String, snapshot: MatchSnapshot, nowMillis: Long): String {
		val opponent = opponentName(snapshot)
		val state = when {
			snapshot.status == MatchStatus.FINISHED -> result(snapshot).text
			snapshot.status == MatchStatus.CANCELLED -> "cancelled"
			snapshot.isMyTurn -> "your turn"
			snapshot.thinking -> "thinking"
			else -> "$opponent's turn"
		}
		val deadline = snapshot.turnDeadlineMillis?.takeIf { snapshot.status == MatchStatus.ACTIVE }
		return buildString {
			append(gameName).append(" vs ").append(opponent).append(" — ").append(state)
			if (deadline != null) append(' ').append(clock(deadline - nowMillis))
		}
	}

	/**
	 * The sound for a snapshot change: the outcome when a game ends, a placement when a move appears (the own move
	 * already sounded when it was sent), and the turn cue when an online opponent hands the turn back.
	 */
	fun cueFor(previous: MatchSnapshot?, current: MatchSnapshot): MinigameSounds.Cue? {
		if (previous == null || previous.round != current.round) return null
		if (previous.status == MatchStatus.ACTIVE && current.status == MatchStatus.FINISHED) {
			return current.myOutcome?.let(MinigameSounds::forOutcome)
		}
		if (current.pendingAction != null && previous.pendingAction == null) return MinigameSounds.Cue.PLACE
		if (current.revision <= previous.revision) return null
		// A hidden opponent action (a Battleship shot, a secret choice) arrives without lastAction: still cue the
		// turn when it hands the turn back.
		if (current.lastAction == null) {
			return if (current.mode == MatchMode.ONLINE && current.isMyTurn && !previous.isMyTurn) MinigameSounds.Cue.TURN else null
		}
		val mine = current.lastActionSeat == current.mySeat
		return when {
			mine && previous.pendingAction != null -> null
			!mine && current.mode == MatchMode.ONLINE && current.isMyTurn -> MinigameSounds.Cue.TURN
			else -> MinigameSounds.Cue.PLACE
		}
	}

	/**
	 * How full the turn clock bar is: the remaining time against the whole turn ([totalMillis], the server's turn
	 * length), so a screen opened mid-turn shows the true share instead of a full bar.
	 */
	fun clockFraction(remainingMillis: Long, totalMillis: Long): Float =
		(remainingMillis.toFloat() / totalMillis.coerceAtLeast(1L)).coerceIn(0f, 1f)

	/**
	 * Resign takes two presses: the first arms it, a second one between [RESIGN_MIN_GAP_MILLIS] and
	 * [RESIGN_CONFIRM_MILLIS] later resigns. [armedAtMillis] is 0 while not armed.
	 */
	fun resignPress(nowMillis: Long, armedAtMillis: Long): ResignPress {
		val sinceArmed = nowMillis - armedAtMillis
		return when {
			sinceArmed < 0L || sinceArmed >= RESIGN_CONFIRM_MILLIS -> ResignPress.ARM
			sinceArmed < RESIGN_MIN_GAP_MILLIS -> ResignPress.IGNORE
			else -> ResignPress.CONFIRM
		}
	}

	/** "1:05" for 65 000 ms; never negative. */
	fun clock(millis: Long): String {
		val seconds = ((millis + 999) / 1000).coerceAtLeast(0)
		return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
	}
}
