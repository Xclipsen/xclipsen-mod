package de.xclipsen.ircbridge.autominer

import java.util.Random

/**
 * The miner's small body moves while it mines: every 8 to 15 seconds a short sneak tap, now and then a double tap. Pure
 * timing on its own [random]; [AutoMinerBot] applies them through the vanilla sneak key and holds them off while the
 * player walks or sneaks themselves.
 */
internal class AutoMinerBodyMoves(private val random: Random = Random()) {
	private var nextTick = Long.MIN_VALUE

	/** A new run at [tick]: the first move comes a full gap later. */
	fun reset(tick: Long) {
		nextTick = tick + gap(MIN_GAP_TICKS, MAX_GAP_TICKS)
	}

	/** A move is due at [tick]. */
	fun due(tick: Long): Boolean = tick >= nextTick

	/** A move started at [tick]: the next one comes a full gap later. */
	fun moved(tick: Long) {
		nextTick = tick + gap(MIN_GAP_TICKS, MAX_GAP_TICKS)
	}

	/** The player acts at [tick]: the due move waits a moment. */
	fun postpone(tick: Long) {
		nextTick = tick + gap(RETRY_MIN_TICKS, RETRY_MAX_TICKS)
	}

	/** Ticks one sneak tap holds the key (about 0.15 to 0.4 s). */
	fun tapTicks(): Int = TAP_MIN_TICKS + random.nextInt(TAP_MAX_TICKS - TAP_MIN_TICKS + 1)

	/** Whether the tap is a double tap. */
	fun doubleTap(): Boolean = random.nextDouble() < DOUBLE_TAP_CHANCE

	/** Ticks between the two taps of a double tap. */
	fun tapGapTicks(): Int = TAP_GAP_MIN_TICKS + random.nextInt(TAP_GAP_MAX_TICKS - TAP_GAP_MIN_TICKS + 1)

	private fun gap(min: Long, max: Long): Long = min + (random.nextDouble() * (max - min)).toLong()

	companion object {
		/** A move every 8 to 15 seconds (ticks). */
		const val MIN_GAP_TICKS = 160L
		const val MAX_GAP_TICKS = 300L
		const val RETRY_MIN_TICKS = 20L
		const val RETRY_MAX_TICKS = 40L
		const val TAP_MIN_TICKS = 3
		const val TAP_MAX_TICKS = 8
		const val DOUBLE_TAP_CHANCE = 0.3
		const val TAP_GAP_MIN_TICKS = 2
		const val TAP_GAP_MAX_TICKS = 4
	}
}
