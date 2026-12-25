package de.xclipsen.ircbridge.automation.travel

import kotlin.math.abs

/**
 * How deep the feet fall on a walk (pure, unit-tested), measured from the last ground they stood on, and what that means
 * for the run ([stopReason]): a fall the walk had not planned lets go of the keys, lands and plans the way back from
 * there; only a very deep one, a harmful landing or a second fall soon after stops the run.
 */
internal class WalkFalls {
	/** Feet when they last stood on the ground, or where a warp left them in the air: where a fall started. */
	var fromX = 0.0
		private set
	var fromY = Double.NaN
		private set
	var fromZ = 0.0
		private set

	/** Blocks the feet are below [fromY] now, in the air; the whole fall in the tick they land. */
	var depth = 0.0
		private set

	private var landed = false
	/** Tick of the last fall that landed: a second one soon after ends the run, also in another trip. */
	private var lastLanding = -1L
	private var lastX = 0.0
	private var lastY = Double.NaN
	private var lastZ = 0.0

	fun reset() {
		fromY = Double.NaN
		lastY = Double.NaN
		depth = 0.0
		landed = false
	}

	/** One tick with the feet at ([x], [y], [z]); true in the tick a fall deeper than [deep] blocks lands. A teleport is no fall. */
	fun update(x: Double, y: Double, z: Double, onGround: Boolean, deep: Double): Boolean {
		if (landed || abs(x - lastX) > TELEPORT || abs(y - lastY) > TELEPORT || abs(z - lastZ) > TELEPORT) reset()
		lastX = x
		lastY = y
		lastZ = z
		depth = if (fromY.isNaN()) 0.0 else (fromY - y).coerceAtLeast(0.0)
		if (!onGround) {
			// In the air without a ground before (a warp ended there): the fall counts from here.
			if (fromY.isNaN()) setFrom(x, y, z)
			return false
		}
		landed = depth > deep
		if (!landed) setFrom(x, y, z)
		return landed
	}

	/**
	 * Why the fall of this tick ends the run, or null: [landed] is what [update] just said; in the air it must be very deep,
	 * or deeper than a planned drop ([maxDrop]) with something [harmful] under the feet.
	 */
	fun stopReason(landed: Boolean, harmful: Boolean, maxDrop: Int, tick: Long): String? {
		if (landed) {
			val since = if (lastLanding < 0) -1L else tick - lastLanding
			lastLanding = tick
			return stopReason(depth, harmful, since)
		}
		return if (depth >= STOP_BLOCKS || (depth > maxDrop && harmful)) stopReason(depth, harmful, -1L) else null
	}

	private fun setFrom(x: Double, y: Double, z: Double) {
		fromX = x
		fromY = y
		fromZ = z
	}

	companion object {
		/** No fall or run moves the feet this far in one tick. */
		private const val TELEPORT = 4.0
		/** This deep the run stops, still in the air. */
		const val STOP_BLOCKS = 12.0
		/** A second fall within this time stops the run: the place is not safe to walk. */
		const val AGAIN_TICKS = 1_200L

		/** Why a fall of [blocks] ends the run, or null when the walk goes on from its landing ([sinceLast]: ticks since the fall before, -1 without one). */
		fun stopReason(blocks: Double, harmful: Boolean, sinceLast: Long): String? {
			val fell = String.format(java.util.Locale.ROOT, "fell %.1f blocks", blocks)
			return when {
				blocks >= STOP_BLOCKS -> "$fell while walking"
				harmful -> "$fell into something harmful while walking"
				sinceLast in 0 until AGAIN_TICKS -> "$fell while walking, the second fall within ${AGAIN_TICKS / 20} s"
				else -> null
			}
		}
	}
}
