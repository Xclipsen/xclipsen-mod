package de.xclipsen.ircbridge.hideonleaf

/**
 * Which open screens the running Hideonleaf bot keeps running with, and which [HideonleafStopCause] the others are; also
 * the cause of a disconnect. The bot tells a screen's [Kind] from its type; the decisions are pure, so they are testable.
 */
internal object HideonleafScreenPolicy {
	enum class Kind {
		/** Opened by the player: the pause menu, chat, the inventory, any mod screen. */
		PLAYER,
		/** A world or server change in progress: the world loading, progress and generic message screens. */
		LOADING,
		/** Shown by the server or the game: a menu, book, sign or dialog, the death or the disconnect screen. */
		SERVER,
	}

	/**
	 * The stop an open screen of [kind] causes, or null while the bot keeps running. [travelling]: the trip to Galatea,
	 * which only waits for warps and steers nothing, so the player may use their own screens meanwhile; [hopping]: a lobby
	 * hop or the trip, whose world changes show loading screens. A screen the server shows is always a failsafe.
	 */
	fun stopCause(kind: Kind, travelling: Boolean, hopping: Boolean): HideonleafStopCause? = when (kind) {
		Kind.SERVER -> HideonleafStopCause.FAILSAFE
		Kind.LOADING -> if (hopping || travelling) null else HideonleafStopCause.FAILSAFE
		Kind.PLAYER -> if (travelling) null else HideonleafStopCause.USER
	}

	/**
	 * A disconnect with the pause menu open (its Disconnect during the trip) is most likely the player's stop; any other
	 * one (a kick, a lost connection) is a failsafe. The bot decides its alert later, by the screen the disconnect ends on.
	 */
	fun disconnectCause(pauseMenuOpen: Boolean): HideonleafStopCause =
		if (pauseMenuOpen) HideonleafStopCause.USER else HideonleafStopCause.FAILSAFE
}
