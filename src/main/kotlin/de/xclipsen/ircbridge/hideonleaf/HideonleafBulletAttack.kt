package de.xclipsen.ircbridge.hideonleaf

import kotlin.random.Random

/**
 * Left-click spam of the fight: Hypixel deflects a Hideonleaf bullet only with a left click now, and a click while the
 * bullet is still at the shell no longer sends it through the shulker, so the bot stands close and clicks at a human
 * rate while a bullet comes at it: 6–8 clicks a second, a fresh random rate for every click, never one per tick.
 */
internal object HideonleafBulletAttack {
	const val MIN_CPS = 6.0
	const val MAX_CPS = 8.0
	private const val TICKS_PER_SECOND = 20.0

	/** Ticks until the next click: 20 / a random rate within [MIN_CPS]..[MAX_CPS] (2.5–3.33 ticks). */
	fun gapTicks(random: Random): Double = TICKS_PER_SECOND / (MIN_CPS + random.nextDouble() * (MAX_CPS - MIN_CPS))

	/**
	 * When the next click is due. The gaps add up from the previous due time while the clicks keep coming (a click less
	 * than a tick late keeps the rate), so whole ticks average out to the drawn rate instead of always rounding up; after
	 * a pause the next gap counts from the click itself.
	 */
	class Spam {
		/** Fractional tick the next click is due at; [Double.NEGATIVE_INFINITY] before the first one. */
		var nextAt = Double.NEGATIVE_INFINITY
			private set

		fun due(tick: Long): Boolean = tick + EPSILON >= nextAt

		fun onClick(tick: Long, gap: Double) {
			nextAt = (if (tick - nextAt < 1.0) nextAt else tick.toDouble()) + gap
		}

		/** A queued click was dropped and never went out: the next one may come right away. */
		fun retry(tick: Long) {
			nextAt = tick.toDouble()
		}

		fun reset() {
			nextAt = Double.NEGATIVE_INFINITY
		}

		private companion object {
			const val EPSILON = 1.0E-9
		}
	}
}
