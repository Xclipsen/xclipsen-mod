package de.xclipsen.ircbridge.hideonleaf

/**
 * Time and re-entry bounds for the Hideonleaf bot's fall guard. One guard gives up after its own limit while the player
 * may still fall, and the next tick starts it again: in a narrow shaft every climb (transmission up) found a landing on
 * the rim and the fall took it again before the click, for minutes. The bot stops (a failsafe) once
 * - the guards have run [MAX_FALL_TICKS] in all without the player standing or swimming in between (a guard that starts
 *   within [CONTINUE_TICKS] of the last guard tick continues the same fall), or
 * - more than [MAX_STARTS] counted guards started within [WINDOW_TICKS] and [RADIUS] blocks (horizontally) of the first
 *   of them (falling at one place again and again). A guard that ends with the player standing or swimming no longer
 *   counts, nor does one the bot starts uncounted: falls in a fight or right after a levitation hit are part of the
 *   fight (a shulker perched high above known ground sends every levitation hit into the guard).
 * Pure bookkeeping on client ticks; the bot calls it from the client thread.
 */
internal class HideonleafFallLoops {
	private var fallingTicks = 0
	private var lastGuardTick = Long.MIN_VALUE / 2
	private var starts = 0
	private var firstStartTick = -1L
	private var firstX = 0.0
	private var firstZ = 0.0
	/** The running guard's start counts in [starts] (until it recovers). */
	private var runningCounted = false

	/**
	 * A guard starts at ([x], [z]) on client tick [tick]: the bound this start exceeds, or null to guard. Only a [counted]
	 * start counts towards [MAX_STARTS]; every start continues or restarts the guard time.
	 */
	fun onStart(tick: Long, x: Double, z: Double, counted: Boolean): String? {
		if (tick - lastGuardTick > CONTINUE_TICKS) fallingTicks = 0
		lastGuardTick = tick
		runningCounted = counted
		if (!counted) return null
		val dx = x - firstX
		val dz = z - firstZ
		if (firstStartTick < 0 || tick - firstStartTick > WINDOW_TICKS || dx * dx + dz * dz > RADIUS * RADIUS) {
			starts = 0
			firstStartTick = tick
			firstX = x
			firstZ = z
		}
		starts++
		return if (starts > MAX_STARTS) {
			"the fall guard started $starts times within ${(tick - firstStartTick) / 20} s at one place without the player standing after it"
		} else {
			null
		}
	}

	/** One tick of a running guard: the time bound it reaches, or null. */
	fun onTick(tick: Long): String? {
		lastGuardTick = tick
		fallingTicks++
		return if (fallingTicks >= MAX_FALL_TICKS) "the fall guard ran ${fallingTicks / 20} s without the player standing" else null
	}

	/** A guard ended with the player standing or swimming: the fall is over, and the guard's start no longer counts. */
	fun onRecovered() {
		fallingTicks = 0
		if (runningCounted && starts > 0) {
			starts--
			if (starts == 0) firstStartTick = -1L
		}
		runningCounted = false
	}

	/** A new run. */
	fun clear() {
		fallingTicks = 0
		lastGuardTick = Long.MIN_VALUE / 2
		starts = 0
		firstStartTick = -1L
		runningCounted = false
	}

	companion object {
		/** Guard time of one fall (20 s: one guard gives up after 10 s, the next one continues the fall). */
		const val MAX_FALL_TICKS = 400
		/** A guard starting this soon after the last guard tick continues the same fall. */
		const val CONTINUE_TICKS = 20L
		/** Counted guard starts at one place within [WINDOW_TICKS] (60 s); one more stops. */
		const val MAX_STARTS = 4
		const val WINDOW_TICKS = 1200L
		const val RADIUS = 16.0
	}
}
