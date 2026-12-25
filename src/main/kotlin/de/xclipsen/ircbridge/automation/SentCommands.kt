package de.xclipsen.ircbridge.automation

/**
 * When the client last sent a command: the player's own, another mod's or one of ours (read-only hook in
 * `ClientCommonPacketListenerMixin`). Hypixel refuses a command that follows another one too closely ("Woah slow
 * down"), so every automated command keeps [GAP_MS] to the last one (the Mineshaft AutoWarp, the Auto Miner's warp).
 */
internal object SentCommands {
	@Volatile
	var lastSentMs = 0L
		private set

	fun onSent(now: Long) {
		lastSentMs = now
	}

	/** A new connection: no command to keep a distance to. */
	fun reset() {
		lastSentMs = 0L
	}

	/** Whether a command may go out at [now] without following the last one too closely. */
	fun maySend(now: Long): Boolean = now - lastSentMs >= GAP_MS

	/** Hypixel refuses commands that follow another command too closely. */
	const val GAP_MS = 1_000L
}
