package de.xclipsen.ircbridge.automation.safety

/**
 * Why a bot stopped, named by every stop call of the bot (never guessed from the reason text). Only a failsafe plays
 * the bot's failsafe alert ([BotFailsafeAlert]).
 */
enum class BotStopCause(val alerts: Boolean) {
	/** The player stopped it: keybind, command, the module switched off, a screen the player opened, the client closing. */
	USER(false),

	/** The run ended normally: the max runtime, Hypixel turning a warp down for good, a limit of the bot, the auto test. */
	END(false),

	/**
	 * A failsafe: an unexpected teleport, world or server change, a screen the server showed, death, damage, a changed
	 * hotbar, an effect that appeared, the island left, a missing item, or failures the bot cannot recover from.
	 */
	FAILSAFE(true),
	;

	/** The chat line announcing a stop for [reason]. */
	fun announcement(reason: String): String = if (this == FAILSAFE) "stopped by a failsafe: $reason" else "stopped: $reason"
}
