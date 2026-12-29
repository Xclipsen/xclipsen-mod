package de.xclipsen.ircbridge.fairysouls

import kotlin.random.Random

/** Standing still for 1 to 3 minutes every 20 to 40 minutes, as Mob Killing does. Ticks; pure. */
internal class RandomBreaks(private val random: Random = Random) {
	private var next = Long.MAX_VALUE
	private var until = 0L

	fun start(tick: Long, enabled: Boolean) {
		until = 0L
		next = if (enabled) tick + BREAK_EVERY_TICKS + random.nextInt(BREAK_EVERY_TICKS) else Long.MAX_VALUE
	}

	fun isOn(tick: Long): Boolean = tick < until

	fun left(tick: Long): Long = (until - tick).coerceAtLeast(0L)

	/** Begins one if it is time; its length in ticks, or null. */
	fun begin(tick: Long): Long? {
		if (tick < next || isOn(tick)) return null
		val length = BREAK_TICKS + random.nextInt(2 * BREAK_TICKS).toLong()
		until = tick + length
		next = until + BREAK_EVERY_TICKS + random.nextInt(BREAK_EVERY_TICKS)
		return length
	}

	companion object {
		const val BREAK_EVERY_TICKS = 24_000
		const val BREAK_TICKS = 1_200
	}
}
