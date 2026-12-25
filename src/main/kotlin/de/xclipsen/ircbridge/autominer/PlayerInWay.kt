package de.xclipsen.ircbridge.autominer

/**
 * Another player in the way of a mining run (la 2026-12-25: players nearby do not matter, only one in the way does).
 * Pure: the engine ([AutoMinerBot]) and the walk ([de.xclipsen.ircbridge.autominer.walk.MinerWalk]) report every time a
 * player hides the block being mined, hides all ore in reach or holds up the walk ([blocked]), and every block mined
 * ([cleared]).
 *
 * The run answers in steps: another block that can be hit, while the hidden one rests for [REST_TICKS] (so the camera
 * does not swing back and forth with a player who steps in and out of the line); with none in sight a short walk to a spot
 * past the player; and once [LIMIT_TICKS] went by without a block mined ([stuck]), the failsafe stop. Time counts only
 * between two reports close to each other, so a long walk or a slow dig in between is not held against the player.
 */
internal class PlayerInWay {
	private var lastTick = NEVER

	/** Ticks lost to players since the last block mined. */
	var lostTicks = 0L
		private set

	/** No progress for [LIMIT_TICKS] because of a player: the run stops. */
	val stuck: Boolean get() = lostTicks >= LIMIT_TICKS

	/** A player is in the way at [tick]. */
	fun blocked(tick: Long) {
		val gap = tick - lastTick
		lostTicks = if (gap <= FORGET_TICKS) lostTicks + gap.coerceIn(0L, MAX_GAP_TICKS) else 0L
		lastTick = tick
	}

	/** The run got on (a block mined, or the player of this client moves themselves): the time starts over. */
	fun cleared() {
		lastTick = NEVER
		lostTicks = 0L
	}

	/** A player is in the way right now: reported within the last [MAX_GAP_TICKS]. */
	fun isBlocked(tick: Long): Boolean = tick - lastTick <= MAX_GAP_TICKS

	companion object {
		private const val NEVER = Long.MIN_VALUE / 2

		/** Ticks (10 s) without progress that stop the run. */
		const val LIMIT_TICKS = 200L

		/** A block a player hides is not picked again for this long (2 s). */
		const val REST_TICKS = 40L

		/** The most one gap between two reports counts: a rest and the pick after it, or a short walk aside. */
		const val MAX_GAP_TICKS = 60L

		/** A gap longer than this: the player was out of the way in between, the time starts over. */
		const val FORGET_TICKS = 100L
	}
}
