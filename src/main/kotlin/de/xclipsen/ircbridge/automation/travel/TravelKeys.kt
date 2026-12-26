package de.xclipsen.ircbridge.automation.travel

import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** The movement keys as vanilla reads them, relative to the camera (pure, any thread). */
internal object TravelKeys {
	/** Per-axis dead zone of the walk keys, relative to the distance: sin 22.5°, so the nearest of eight directions wins. */
	const val KEY_DEADZONE = 0.38268343236508984

	/** The walk keys move the feet one tick after they are set (the bot runs at the end of the client tick). */
	private const val KEY_LEAD_SECONDS = 0.05

	/** Bound of the camera's turn the key choice leads by (degrees): a guess, not a reason to aim past a direction. */
	private const val MAX_KEY_LEAD = 30.0

	/**
	 * Movement keys towards ([dx], [dz]) for a camera at [yaw] degrees: [0] forward (+1) / back (-1), [1] left (+1) /
	 * right (-1), each axis pressed only past [deadzone] (so a walk presses one of 8 directions, not the exact one).
	 */
	fun keyAxes(yaw: Float, dx: Double, dz: Double, deadzone: Double): IntArray {
		val radians = Math.toRadians(yaw.toDouble())
		val along = dx * -sin(radians) + dz * cos(radians)
		// Minecraft's left strafe moves along (cos yaw, sin yaw).
		val side = dx * cos(radians) + dz * sin(radians)
		return intArrayOf(axis(along, deadzone), axis(side, deadzone))
	}

	private fun axis(value: Double, deadzone: Double): Int = if (value > deadzone) 1 else if (value < -deadzone) -1 else 0

	/**
	 * Horizontal push (x, z) of one tick of the keys [forward] / [left] ([keyAxes]) for a camera at [yaw] degrees:
	 * [push] blocks per tick along the pressed direction, (0, 0) without a key. The push itself is the movement-speed
	 * attribute times [keyInputScale] (on normal ground; Minecraft keeps 0.546 of the motion per tick).
	 */
	fun keyPush(yaw: Float, forward: Int, left: Int, push: Double): DoubleArray {
		val radians = Math.toRadians(yaw.toDouble())
		val x = forward * -sin(radians) + left * cos(radians)
		val z = forward * cos(radians) + left * sin(radians)
		val length = sqrt(x * x + z * z)
		if (length < 1.0E-9) return doubleArrayOf(0.0, 0.0)
		return doubleArrayOf(x / length * push, z / length * push)
	}

	/** The yaw the keys [forward] / [left] push towards for a camera at [yaw]. */
	fun keyDirection(yaw: Float, forward: Int, left: Int): Float = yaw - Math.toDegrees(atan2(left.toDouble(), forward.toDouble())).toFloat()

	/**
	 * Length of the movement input of the keys [forward] / [left] ([keyAxes]) as vanilla (26.3) builds it: the key
	 * vector normalised (KeyboardInput), scaled by 0.98 and, when [sneaking] (crouching in that tick), by the
	 * sneaking-speed attribute [sneakSpeed] (LocalPlayer.modifyInput), then stretched towards the unit square
	 * (modifyInputSpeedForSquareMovement: × √2 on a diagonal, at most 1). Walking straight 0.98, diagonally 1.0; sneaking
	 * at the default 0.3 straight 0.294, diagonally 0.416. 0 without a key. Times the movement-speed attribute it is the
	 * push of one tick on normal ground: a straight walk settles at 0.98 / (1 - 0.546) ≈ 2.16 × the attribute per tick.
	 */
	fun keyInputScale(forward: Int, left: Int, sneaking: Boolean, sneakSpeed: Double): Double {
		if (forward == 0 && left == 0) return 0.0
		val diagonal = if (forward != 0 && left != 0) sqrt(2.0) else 1.0
		return minOf(0.98 * (if (sneaking) sneakSpeed else 1.0) * diagonal, 1.0)
	}

	/**
	 * The camera yaw the keys set now move the feet with: [yaw] turned on at [yawSpeed] (degrees/second) for
	 * [KEY_LEAD_SECONDS], at most [MAX_KEY_LEAD] degrees and never past the turn left to [targetYaw] (the camera eases
	 * into it). No lead while the camera moves away from [targetYaw] (an overshoot swinging back) or without a target.
	 */
	fun keyYaw(yaw: Float, yawSpeed: Double, targetYaw: Float): Float {
		if (targetYaw.isNaN()) return yaw
		val lead = yawSpeed * KEY_LEAD_SECONDS
		val left = Mth.wrapDegrees(targetYaw - yaw).toDouble()
		if (lead * left <= 0.0) return yaw
		val bound = minOf(abs(left), MAX_KEY_LEAD)
		return yaw + lead.coerceIn(-bound, bound).toFloat()
	}
}
