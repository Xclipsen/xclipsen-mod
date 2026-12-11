package de.xclipsen.ircbridge.automation.travel

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The movement keys that steer toward a direction [keys]`(delta)` degrees off the view (Minecraft's yaw grows
 * clockwise seen from above: a positive delta lies to the right): forward while it lies within [FORWARD_DEGREES], with
 * a strafe toward its side beyond [STRAIGHT_DEGREES]; beyond that up to [STRAFE_DEGREES] the strafe alone while the
 * camera turns; farther, nothing until the camera has turned. Shared by the follow walk ([TravelExecutor]) and the farm
 * bot's direct chase. Pure.
 */
internal object SteerKeys {
	const val FORWARD = 1
	const val LEFT = 2
	const val RIGHT = 4

	/** Within this angle forward alone (the camera corrects the rest). */
	const val STRAIGHT_DEGREES = 20.0

	/** Forward stays down (with a strafe) up to this angle: a turn below it never stops the run. */
	const val FORWARD_DEGREES = 80.0

	/** Beyond [FORWARD_DEGREES] up to this angle the strafe alone; beyond, nothing. */
	const val STRAFE_DEGREES = 120.0

	fun keys(delta: Double): Int {
		val off = abs(delta)
		if (off > STRAFE_DEGREES) return 0
		val side = if (off <= STRAIGHT_DEGREES) 0 else if (delta > 0.0) RIGHT else LEFT
		return if (off <= FORWARD_DEGREES) FORWARD or side else side
	}

	/**
	 * The unit direction the key [bits] push the player in, facing [yawDegrees], into [out] (vanilla normalises a
	 * diagonal input); false for no push.
	 */
	fun direction(bits: Int, yawDegrees: Float, out: DoubleArray): Boolean {
		val forward = if (bits and FORWARD != 0) 1.0 else 0.0
		val strafe = (if (bits and LEFT != 0) 1.0 else 0.0) - (if (bits and RIGHT != 0) 1.0 else 0.0)
		if (forward == 0.0 && strafe == 0.0) return false
		val radians = Math.toRadians(yawDegrees.toDouble())
		val sin = sin(radians)
		val cos = cos(radians)
		// Facing (-sin, cos); the left key pushes along (cos, sin).
		val x = -sin * forward + cos * strafe
		val z = cos * forward + sin * strafe
		val length = sqrt(x * x + z * z)
		out[0] = x / length
		out[1] = z / length
		return true
	}
}
