package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.safety.BotChat

/**
 * Hypixel's answer to a `/warp` in a chat line. Every pattern is anchored at the start of the line and another player's
 * line never counts, so nobody can fake an answer in chat. Pure.
 */
internal sealed interface WarpReply {
	/** "Warping...": the teleport comes. */
	data object Accepted : WarpReply

	/** Turned down until [seconds] have passed since the last warp. */
	data class Cooldown(val seconds: Int) : WarpReply

	/** The account has not unlocked the destination. */
	data object Locked : WarpReply

	/** Hypixel knows no destination of that name. */
	data object Unknown : WarpReply

	/** "Couldn't warp you! Try again later." */
	data object TryLater : WarpReply

	/** Another "You can't …" line: only an answer right after the command ([WarpCommand.REFUSAL_WINDOW_MS]). */
	data class Refused(val line: String) : WarpReply

	companion object {
		private const val NOT = "(?:haven['’]?t|have not)"
		private val COOLDOWN = Regex("^Please wait (\\d{1,4}) seconds? between SkyBlock warps", RegexOption.IGNORE_CASE)
		private val LOCKED = Regex("^You $NOT(?: yet)? unlocked (?:this|that) (?:fast travel|warp|destination)", RegexOption.IGNORE_CASE)
		private val UNKNOWN = Regex("^Unknown destination\\b", RegexOption.IGNORE_CASE)
		private val TRY_LATER = Regex("^Couldn['’]?t warp you\\b", RegexOption.IGNORE_CASE)
		private val REFUSED = Regex("^You (?:can['’]?t|cannot)\\b", RegexOption.IGNORE_CASE)
		private const val MAX_COOLDOWN_SECONDS = 60

		/** The answer in [line] (with or without colour codes), or null when it is none. */
		fun of(line: String): WarpReply? {
			val text = BotChat.plain(line)
			val reply = when {
				text.startsWith("Warping", ignoreCase = true) -> Accepted
				LOCKED.containsMatchIn(text) -> Locked
				UNKNOWN.containsMatchIn(text) -> Unknown
				TRY_LATER.containsMatchIn(text) -> TryLater
				REFUSED.containsMatchIn(text) -> Refused(text)
				else -> COOLDOWN.find(text)?.let { Cooldown(it.groupValues[1].toInt().coerceIn(1, MAX_COOLDOWN_SECONDS)) }
			} ?: return null
			return reply.takeIf { BotChat.parsePlayerLine(text) == null }
		}
	}
}
