package de.xclipsen.ircbridge.mobkill.crux

import net.minecraft.core.BlockPos
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Angles between a look and places. Pure. */
internal object Bearings {
	/** The yaw from ([x], [z]) towards ([toX], [toZ]). */
	fun yaw(x: Double, z: Double, toX: Double, toZ: Double): Double = Math.toDegrees(atan2(-(toX - x), toZ - z))

	/** [degrees] between -180 and 180. */
	fun wrap(degrees: Double): Double = degrees - 360.0 * kotlin.math.floor((degrees + 180.0) / 360.0)

	/** Degrees (0..180) between the look along [yaw] and [pitch] from ([x], [y], [z]) and the point ([toX], [toY], [toZ]). */
	fun angle(yaw: Double, pitch: Double, x: Double, y: Double, z: Double, toX: Double, toY: Double, toZ: Double): Double {
		val dx = toX - x
		val dy = toY - y
		val dz = toZ - z
		val length = sqrt(dx * dx + dy * dy + dz * dz)
		if (length < 1.0E-6) return 0.0
		val level = cos(Math.toRadians(pitch))
		val lookX = -sin(Math.toRadians(yaw)) * level
		val lookY = -sin(Math.toRadians(pitch))
		val lookZ = cos(Math.toRadians(yaw)) * level
		return Math.toDegrees(acos(((lookX * dx + lookY * dy + lookZ * dz) / length).coerceIn(-1.0, 1.0)))
	}

	/** Degrees between the look of [view] and the middle of the top of [block]. */
	fun angleTo(view: MobView, block: Long): Double = angle(
		view.yaw.toDouble(), view.pitch.toDouble(), view.x, view.eyeY, view.z, BlockPos.getX(block) + 0.5, BlockPos.getY(block) + 1.0, BlockPos.getZ(block) + 0.5,
	)

	/**
	 * The look that is farthest from all of [places] (x, z) seen from ([x], [z]): in the middle of the widest gap between them, level. When they
	 * are all around and no gap leaves [least] degrees to both sides, straight up, 90 degrees from all of them. [now] stays as long as
	 * it is nearly as good, so the look does not swing; of two gaps that are alike it is the one with the shorter turn.
	 */
	fun away(x: Double, z: Double, places: List<Pair<Double, Double>>, now: Float, least: Double = LEAST_DEGREES): FloatArray {
		if (places.isEmpty()) return floatArrayOf(now, 0.0f)
		val bearings = places.map { (toX, toZ) -> wrap(yaw(x, z, toX, toZ)) }.sorted()
		fun clearance(yaw: Double): Double = bearings.minOf { kotlin.math.abs(wrap(it - yaw)) }
		// The middle of every gap, and how much it leaves to both sides.
		val gaps = bearings.mapIndexed { index, bearing ->
			val gap = if (index == bearings.lastIndex) bearings.first() + 360.0 - bearing else bearings[index + 1] - bearing
			wrap(bearing + gap / 2) to gap / 2
		}
		val widest = gaps.maxOf { it.second }
		if (widest < least) return floatArrayOf(now, STRAIGHT_UP)
		if (clearance(now.toDouble()) >= widest - AS_GOOD_DEGREES) return floatArrayOf(now, 0.0f)
		val nearest = gaps.filter { it.second >= maxOf(least, widest - AS_GOOD_DEGREES) }.minBy { kotlin.math.abs(wrap(it.first - now)) }
		return floatArrayOf(nearest.first.toFloat(), 0.0f)
	}

	fun distance(x: Double, z: Double, toX: Double, toZ: Double): Double = hypot(toX - x, toZ - z)

	private const val LEAST_DEGREES = 90.0
	private const val AS_GOOD_DEGREES = 8.0
	private const val STRAIGHT_UP = -90.0f
}
