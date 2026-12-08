package de.xclipsen.ircbridge.freecam

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The free-flying camera of the box picker: position, look and velocity. [tick] integrates one client tick in the
 * style of creative flight; [renderX], [renderY] and [renderZ] interpolate between the last two ticks for smooth
 * frames. Mouse look ([turn]) applies per frame, like the player's own rotation. Pure state, no Minecraft access.
 */
internal class FreecamCamera {
	var x = 0.0
		private set
	var y = 0.0
		private set
	var z = 0.0
		private set
	private var previousX = 0.0
	private var previousY = 0.0
	private var previousZ = 0.0
	private var velocityX = 0.0
	private var velocityY = 0.0
	private var velocityZ = 0.0

	/** Degrees, Minecraft's convention: 0 looks towards +Z, 90 towards -X. */
	var yaw = 0.0f
		private set

	/** Degrees, -90 (up) to 90 (down). */
	var pitch = 0.0f
		private set

	/** Base speed in blocks per tick; the boost multiplies it by [BOOST_FACTOR]. */
	var speed = FreecamGeometry.DEFAULT_SPEED
		set(value) {
			field = FreecamGeometry.clampSpeed(value)
		}

	fun reset(x: Double, y: Double, z: Double, yaw: Float, pitch: Float) {
		this.x = x
		this.y = y
		this.z = z
		previousX = x
		previousY = y
		previousZ = z
		velocityX = 0.0
		velocityY = 0.0
		velocityZ = 0.0
		this.yaw = yaw
		this.pitch = pitch.coerceIn(-90.0f, 90.0f)
	}

	/** Mouse look with the semantics of Entity.turn: 0.15 degrees per unit, pitch clamped to straight up or down. */
	fun turn(deltaX: Double, deltaY: Double) {
		yaw += (deltaX * TURN_SCALE).toFloat()
		pitch = (pitch + (deltaY * TURN_SCALE).toFloat()).coerceIn(-90.0f, 90.0f)
	}

	/**
	 * One client tick of flight. [forward] (+1 forwards) and [strafe] (+1 left, like vanilla's move vector) move along the
	 * yaw only, so looking down does not dive; a diagonal is as fast as a straight line. [vertical] is +1 up, -1 down. The
	 * velocity closes half of the gap to the target speed per tick, so starts and stops are smooth. The position then
	 * stays inside a sphere of [maxDistance] around the anchor (the player's eye).
	 */
	fun tick(
		forward: Float,
		strafe: Float,
		vertical: Float,
		boost: Boolean,
		anchorX: Double,
		anchorY: Double,
		anchorZ: Double,
		maxDistance: Double,
	) {
		previousX = x
		previousY = y
		previousZ = z
		var forwardInput = forward.coerceIn(-1.0f, 1.0f).toDouble()
		var strafeInput = strafe.coerceIn(-1.0f, 1.0f).toDouble()
		val horizontalLength = sqrt(forwardInput * forwardInput + strafeInput * strafeInput)
		if (horizontalLength > 1.0) {
			forwardInput /= horizontalLength
			strafeInput /= horizontalLength
		}
		val tickSpeed = speed * if (boost) BOOST_FACTOR else 1.0
		val yawRadians = Math.toRadians(yaw.toDouble())
		val sinYaw = sin(yawRadians)
		val cosYaw = cos(yawRadians)
		// Entity.getInputVector: forward is (-sin, cos), left is (cos, sin) on the x/z plane.
		val targetX = (strafeInput * cosYaw - forwardInput * sinYaw) * tickSpeed
		val targetZ = (forwardInput * cosYaw + strafeInput * sinYaw) * tickSpeed
		val targetY = vertical.coerceIn(-1.0f, 1.0f) * tickSpeed
		velocityX = approach(velocityX, targetX)
		velocityY = approach(velocityY, targetY)
		velocityZ = approach(velocityZ, targetZ)
		x += velocityX
		y += velocityY
		z += velocityZ

		val offsetX = x - anchorX
		val offsetY = y - anchorY
		val offsetZ = z - anchorZ
		val scale = FreecamGeometry.sphereScale(offsetX * offsetX + offsetY * offsetY + offsetZ * offsetZ, maxDistance)
		if (scale < 1.0) {
			x = anchorX + offsetX * scale
			y = anchorY + offsetY * scale
			z = anchorZ + offsetZ * scale
		}
	}

	/** Stops in place: no velocity, and the next frames show the current position without interpolating. */
	fun hold() {
		previousX = x
		previousY = y
		previousZ = z
		velocityX = 0.0
		velocityY = 0.0
		velocityZ = 0.0
	}

	fun renderX(partialTick: Float): Double = previousX + (x - previousX) * partialTick

	fun renderY(partialTick: Float): Double = previousY + (y - previousY) * partialTick

	fun renderZ(partialTick: Float): Double = previousZ + (z - previousZ) * partialTick

	/** Speed of the last tick in blocks per tick. */
	fun currentSpeed(): Double = sqrt(velocityX * velocityX + velocityY * velocityY + velocityZ * velocityZ)

	private fun approach(current: Double, target: Double): Double {
		val next = current + (target - current) * SMOOTHING
		return if (target == 0.0 && kotlin.math.abs(next) < STOP_EPSILON) 0.0 else next
	}

	companion object {
		const val BOOST_FACTOR = 3.0
		const val SMOOTHING = 0.5
		private const val TURN_SCALE = 0.15
		private const val STOP_EPSILON = 1.0e-4
	}
}
