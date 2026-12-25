package de.xclipsen.ircbridge.autominer

import java.util.Random

/**
 * The miner's rare human pauses between two blocks: now and then a short hesitation before a long turn, and every minute
 * or two a short glance away from the vein (the attack key stays held; the bot only glances where the crosshair meets no
 * block in reach). Pure decisions on their own [random]; [AutoMinerBot] applies them. Together they cost about 2 % of
 * the mining time.
 */
internal class AutoMinerLookQuirks(private val random: Random = Random()) {
	private var nextGlanceTick = Long.MIN_VALUE

	/** A new run at [tick]: the first glance comes a full gap later. */
	fun reset(tick: Long) {
		nextGlanceTick = tick + gapTicks(GLANCE_MIN_GAP_TICKS, GLANCE_MAX_GAP_TICKS)
	}

	/** Ticks to hesitate before a turn of [degrees] to the next block; 0 for none (short turns never hesitate). */
	fun hesitationTicks(degrees: Double): Int =
		if (degrees >= HESITATE_MIN_DEGREES && random.nextDouble() < HESITATE_CHANCE) {
			HESITATE_MIN_TICKS + random.nextInt(HESITATE_MAX_TICKS - HESITATE_MIN_TICKS + 1)
		} else {
			0
		}

	/** A glance is due between two blocks at [tick]. */
	fun glanceDue(tick: Long): Boolean = tick >= nextGlanceTick

	/** The glance at [tick] took place: the next one comes a full gap later. */
	fun glanced(tick: Long) {
		nextGlanceTick = tick + gapTicks(GLANCE_MIN_GAP_TICKS, GLANCE_MAX_GAP_TICKS)
	}

	/** No clear direction for a due glance at [tick]: try again a little later. */
	fun postponeGlance(tick: Long) {
		nextGlanceTick = tick + gapTicks(GLANCE_RETRY_MIN_TICKS, GLANCE_RETRY_MAX_TICKS)
	}

	/**
	 * A glance's turn from the current look into [out] (yaw, pitch offsets in degrees; negative pitch looks up): 10 to
	 * 25 degrees, mostly sideways and upwards, now and then a little down.
	 */
	fun glanceOffset(out: DoubleArray) {
		val degrees = GLANCE_MIN_DEGREES + random.nextDouble() * (GLANCE_MAX_DEGREES - GLANCE_MIN_DEGREES)
		// Angle from straight up (0) over the side (90) to a little below it (up to 120), on either side.
		val angle = Math.toRadians(random.nextDouble() * GLANCE_MAX_SIDE_ANGLE)
		val side = if (random.nextBoolean()) 1.0 else -1.0
		out[0] = side * degrees * kotlin.math.sin(angle)
		out[1] = -degrees * kotlin.math.cos(angle)
	}

	/** Ticks a glance lasts from its turn away to the turn back (about 300 to 500 ms). */
	fun glanceTicks(): Int = GLANCE_MIN_TICKS + random.nextInt(GLANCE_MAX_TICKS - GLANCE_MIN_TICKS + 1)

	private fun gapTicks(min: Long, max: Long): Long = min + (random.nextDouble() * (max - min)).toLong()

	companion object {
		/** Only turns this long (degrees) hesitate, and only this share of them, for a few ticks. */
		const val HESITATE_MIN_DEGREES = 35.0
		const val HESITATE_CHANCE = 0.1
		const val HESITATE_MIN_TICKS = 2
		const val HESITATE_MAX_TICKS = 4
		/** A glance every one to two minutes (ticks); one without a clear direction is tried again soon. */
		const val GLANCE_MIN_GAP_TICKS = 1200L
		const val GLANCE_MAX_GAP_TICKS = 2400L
		const val GLANCE_RETRY_MIN_TICKS = 100L
		const val GLANCE_RETRY_MAX_TICKS = 200L
		const val GLANCE_MIN_DEGREES = 10.0
		const val GLANCE_MAX_DEGREES = 25.0
		const val GLANCE_MAX_SIDE_ANGLE = 120.0
		const val GLANCE_MIN_TICKS = 6
		const val GLANCE_MAX_TICKS = 10
		/** Directions a due glance tries before it is postponed. */
		const val GLANCE_TRIES = 6
	}
}
