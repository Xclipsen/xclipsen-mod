package de.xclipsen.ircbridge.hideonleaf

import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Where the camera looks while the bot walks (pure, safe on any thread). The walk keys move the feet towards the next
 * cell relative to the camera ([HideonleafIntercept.keyAxes] with [KEY_DEADZONE]: the nearest of the eight WASD
 * directions), so the camera no longer has to face the way before the feet move:
 * - While the run is on its way, the camera faces it and looks at the ground [MIN_AHEAD]..[MAX_AHEAD] blocks ahead
 *   along the path ([lookAheadPitch]), not at the floor under the feet or at the next teleport's pitch.
 * - On the last [STRAFE_REMAINING] blocks before a teleport, the camera turns to that teleport's aim and the keys walk the
 *   rest ([strafeDirection]): a short walk to a teleport stand is a sidestep with the eyes on the next target instead of
 *   a turn into the walk and straight back.
 *
 * Vanilla normalises the WASD vector, so a diagonal or sideways key moves the feet as fast as forward alone; the walk
 * model only needs the direction the keys push in ([moveOffset]).
 */
internal object HideonleafWalkLook {
	/** The look point lies this high above the floor of the walk cells. */
	const val LOOK_POINT_HEIGHT = 0.1

	/** Bounds of the look-ahead pitch (degrees, positive is down). */
	const val MIN_PITCH = 6.0f
	const val MAX_PITCH = 50.0f

	/** Distance (blocks along the path) of the look point, drawn per walk within this range. */
	const val MIN_AHEAD = 3.0
	const val MAX_AHEAD = 4.5

	/** The camera turns to the next teleport's aim once this many blocks of the walk are left (no sprint from there on). */
	const val STRAFE_REMAINING = HideonleafWalkModel.SPRINT_REMAINING

	/** A key direction is kept until another one brings the camera this much (degrees) closer to the look yaw. */
	const val STRAFE_SWITCH_MARGIN = 12.0f

	/** Per-axis dead zone of the walk keys, relative to the distance: sin 22.5°, so the nearest of eight directions wins. */
	const val KEY_DEADZONE = 0.38268343236508984

	/** No key direction chosen yet ([strafeDirection]). */
	const val NO_DIRECTION = Int.MIN_VALUE

	/** Duration factor of the camera's turn to the next aim while the feet walk (> 1 is slower than a standing turn). */
	const val STRAFE_TURN_PACE = 1.4f

	/** The walk keys move the feet one tick after they are set (the bot runs at the end of the client tick). */
	const val KEY_LEAD_SECONDS = 0.05

	/** Bound of the camera's turn the key choice leads by (degrees): a guess, not a reason to aim past a direction. */
	const val MAX_KEY_LEAD = 30.0

	/**
	 * Pitch (degrees) at the ground [ahead] blocks along the walk from the feet at ([x], [z]) with the eyes at [eyeY]:
	 * through the centres of [path] cells from [index] on, the floor height interpolated between them. Past the last cell
	 * the ground counts as level with it. Within [MIN_PITCH]..[MAX_PITCH].
	 */
	fun lookAheadPitch(path: List<Long>, index: Int, x: Double, eyeY: Double, z: Double, ahead: Double): Float {
		if (path.isEmpty()) return MIN_PITCH
		var fromX = x
		var fromZ = z
		var fromY = BlockPos.getY(path[index.coerceIn(0, path.size - 1)]).toDouble()
		var left = ahead
		var groundY = fromY
		for (i in index.coerceAtLeast(0) until path.size) {
			val cell = path[i]
			val toX = BlockPos.getX(cell) + 0.5
			val toZ = BlockPos.getZ(cell) + 0.5
			val toY = BlockPos.getY(cell).toDouble()
			val length = sqrt((toX - fromX) * (toX - fromX) + (toZ - fromZ) * (toZ - fromZ))
			if (length >= left) {
				groundY = fromY + (toY - fromY) * (if (length > 1.0E-9) left / length else 1.0)
				left = 0.0
				break
			}
			left -= length
			fromX = toX
			fromZ = toZ
			fromY = toY
			groundY = toY
		}
		val pitch = Math.toDegrees(atan2(eyeY - (groundY + LOOK_POINT_HEIGHT), ahead)).toFloat()
		return pitch.coerceIn(MIN_PITCH, MAX_PITCH)
	}

	/**
	 * The key direction k (camera at [heading] − k · 45°, so the keys push along [heading]) that keeps the camera nearest
	 * [lookYaw]; within -3..4 (4 is back). The [current] one stays until another brings the camera
	 * [STRAFE_SWITCH_MARGIN] closer, so the camera does not flip between two of them where they are about equally near.
	 */
	fun strafeDirection(heading: Float, lookYaw: Float, current: Int): Int {
		var best = (Mth.wrapDegrees(heading - lookYaw) / 45.0f).roundToInt()
		if (best == -4) best = 4
		if (current == NO_DIRECTION || current == best) return best
		val currentError = abs(Mth.wrapDegrees(heading - current * 45.0f - lookYaw))
		val bestError = abs(Mth.wrapDegrees(heading - best * 45.0f - lookYaw))
		return if (currentError - bestError > STRAFE_SWITCH_MARGIN) best else current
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

	/** Yaw (degrees) of the leg from column [from] to column [to]; NaN when both are the same column. */
	fun legYaw(from: Long, to: Long): Float {
		val dx = (BlockPos.getX(to) - BlockPos.getX(from)).toDouble()
		val dz = (BlockPos.getZ(to) - BlockPos.getZ(from)).toDouble()
		if (dx == 0.0 && dz == 0.0) return Float.NaN
		return Math.toDegrees(atan2(-dx, dz)).toFloat()
	}

	/**
	 * Direction (degrees relative to the camera yaw, positive to the right) the keys [forward] / [left] of
	 * [HideonleafIntercept.keyAxes] push the feet in; NaN without a key.
	 */
	fun moveOffset(forward: Int, left: Int): Float {
		if (forward == 0 && left == 0) return Float.NaN
		return Math.toDegrees(atan2(-left.toDouble(), forward.toDouble())).toFloat()
	}
}
