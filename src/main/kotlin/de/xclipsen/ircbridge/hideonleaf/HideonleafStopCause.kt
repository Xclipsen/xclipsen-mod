package de.xclipsen.ircbridge.hideonleaf

/**
 * Why the Hideonleaf bot stopped, named by every [HideonleafBot.stop] call (never guessed from the reason text). Only a
 * failsafe plays the failsafe alert ([HideonleafMacroOptions.playFailsafeAlert]).
 */
enum class HideonleafStopCause(val alerts: Boolean) {
	/** The player stopped it: keybind, command, the module switched off, a screen the player opened, the client closing. */
	USER(false),

	/** The run ended normally: the max runtime, Hypixel turning the trip to Galatea down for good, the auto test. */
	END(false),

	/**
	 * A failsafe: an unexpected teleport, world or server change, a screen the server showed, death, damage, a changed
	 * hotbar, an effect that appeared, Galatea left, a missing Aspect of the Void, or failures the bot cannot recover from.
	 */
	FAILSAFE(true),
	;

	/** The chat line announcing a stop for [reason]. */
	fun announcement(reason: String): String = if (this == FAILSAFE) "stopped by a failsafe: $reason" else "stopped: $reason"
}
