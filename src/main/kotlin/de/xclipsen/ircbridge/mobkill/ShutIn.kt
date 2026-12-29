package de.xclipsen.ircbridge.mobkill

/**
 * How long the feet have been where no way leads out, to no mob and no place: while they are, a warp may take the mana kept for the heal item, and once
 * that would have come back and none led out either, the run ends. Pure.
 */
internal class ShutIn {
	private var since = -1L

	val isIn: Boolean get() = since >= 0

	/** A trip was given up at [tick], [shutIn] or for another reason: true when that has been so for too long. */
	fun gaveUp(tick: Long, shutIn: Boolean): Boolean {
		if (!shutIn) clear() else if (since < 0) since = tick
		return isIn && tick - since >= LIMIT_TICKS
	}

	/** A way leads somewhere again. */
	fun clear() {
		since = -1L
	}

	companion object {
		/** In the Rift the 60 mana of a warp take 30 s to come back, and a look for a way up to 5. */
		const val LIMIT_TICKS = 700L
	}
}
