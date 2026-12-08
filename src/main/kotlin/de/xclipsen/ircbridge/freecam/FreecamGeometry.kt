package de.xclipsen.ircbridge.freecam

import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** A block box picked from two corners: inclusive block coordinates, min <= max on every axis. */
data class PickedBox(
	val minX: Int,
	val minY: Int,
	val minZ: Int,
	val maxX: Int,
	val maxY: Int,
	val maxZ: Int,
) {
	val sizeX: Int get() = maxX - minX + 1
	val sizeY: Int get() = maxY - minY + 1
	val sizeZ: Int get() = maxZ - minZ + 1

	/** Number of blocks inside the box; a Long, so even a box across a whole world cannot overflow. */
	val volume: Long get() = sizeX.toLong() * sizeY * sizeZ

	val min: BlockPos get() = BlockPos(minX, minY, minZ)
	val max: BlockPos get() = BlockPos(maxX, maxY, maxZ)

	fun contains(x: Int, y: Int, z: Int): Boolean = x in minX..maxX && y in minY..maxY && z in minZ..maxZ

	companion object {
		/** The box spanned by two corner blocks in any order; both corners are inside it. */
		fun of(a: BlockPos, b: BlockPos): PickedBox = of(a.x, a.y, a.z, b.x, b.y, b.z)

		fun of(ax: Int, ay: Int, az: Int, bx: Int, by: Int, bz: Int): PickedBox =
			PickedBox(minOf(ax, bx), minOf(ay, by), minOf(az, bz), maxOf(ax, bx), maxOf(ay, by), maxOf(az, bz))
	}
}

/**
 * Pure math of the freecam box picker: the look vector, the block raycast, the air target and the speed and distance
 * steps. No Minecraft state, no allocations on the per-frame paths ([raycast] writes into a reused [RayHit]).
 */
internal object FreecamGeometry {
	/** Blocks the picker raycast reaches from the camera. */
	const val PICK_RANGE = 64.0

	const val MIN_AIR_DISTANCE = 1
	const val MAX_AIR_DISTANCE = 64
	const val DEFAULT_AIR_DISTANCE = 6

	/** Base camera speed in blocks per tick (20 ticks per second): 1 to 60 blocks per second, 10 by default. */
	const val MIN_SPEED = 0.05
	const val MAX_SPEED = 3.0
	const val DEFAULT_SPEED = 0.5

	/** One scroll notch multiplies or divides the base speed by this factor. */
	const val SPEED_STEP_FACTOR = 1.25

	/** The camera stays inside a sphere around the player's eye of the effective render distance, within these bounds. */
	const val MIN_CAMERA_DISTANCE = 32.0
	const val MAX_CAMERA_DISTANCE = 256.0

	/** Whether the ray hits the block at x, y, z; called for every block the ray passes, nearest first. */
	fun interface BlockProbe {
		fun isHit(x: Int, y: Int, z: Int): Boolean
	}

	/** Result of [raycast], reused between calls. */
	class RayHit {
		var x = 0
		var y = 0
		var z = 0

		/** Distance from the ray origin to where the ray enters the block. */
		var distance = 0.0
	}

	/** Unit look vector x of a camera with Minecraft's yaw and pitch in degrees (same convention as Entity.calculateViewVector). */
	fun lookX(yaw: Float, pitch: Float): Double = sin(-yaw * DEG_TO_RAD) * cos(pitch * DEG_TO_RAD)

	fun lookY(pitch: Float): Double = -sin(pitch * DEG_TO_RAD)

	fun lookZ(yaw: Float, pitch: Float): Double = cos(-yaw * DEG_TO_RAD) * cos(pitch * DEG_TO_RAD)

	/**
	 * Walks the blocks along the ray from (ox, oy, oz) in the unit direction (dx, dy, dz) up to [range] blocks
	 * (Amanatides-Woo traversal) and stores the first block [probe] reports as hit in [out]. The block the origin lies in
	 * never counts, so a camera that flew into a wall still targets the blocks in front of it. Returns false on a miss.
	 */
	fun raycast(
		ox: Double,
		oy: Double,
		oz: Double,
		dx: Double,
		dy: Double,
		dz: Double,
		range: Double,
		probe: BlockProbe,
		out: RayHit,
	): Boolean {
		if (!(range > 0.0) || (dx == 0.0 && dy == 0.0 && dz == 0.0)) return false
		var x = floor(ox).toInt()
		var y = floor(oy).toInt()
		var z = floor(oz).toInt()
		val stepX = if (dx > 0.0) 1 else -1
		val stepY = if (dy > 0.0) 1 else -1
		val stepZ = if (dz > 0.0) 1 else -1
		val deltaX = if (dx != 0.0) abs(1.0 / dx) else Double.POSITIVE_INFINITY
		val deltaY = if (dy != 0.0) abs(1.0 / dy) else Double.POSITIVE_INFINITY
		val deltaZ = if (dz != 0.0) abs(1.0 / dz) else Double.POSITIVE_INFINITY
		var nextX = boundaryDistance(ox, x, dx)
		var nextY = boundaryDistance(oy, y, dy)
		var nextZ = boundaryDistance(oz, z, dz)
		while (true) {
			val distance: Double
			if (nextX <= nextY && nextX <= nextZ) {
				distance = nextX
				x += stepX
				nextX += deltaX
			} else if (nextY <= nextZ) {
				distance = nextY
				y += stepY
				nextY += deltaY
			} else {
				distance = nextZ
				z += stepZ
				nextZ += deltaZ
			}
			if (distance > range) return false
			if (probe.isHit(x, y, z)) {
				out.x = x
				out.y = y
				out.z = z
				out.distance = distance
				return true
			}
		}
	}

	/** Block coordinate of the point [distance] blocks along the unit direction from the origin, on one axis. */
	fun airCoordinate(origin: Double, direction: Double, distance: Int): Int = floor(origin + direction * distance).toInt()

	fun clampAirDistance(distance: Int): Int = distance.coerceIn(MIN_AIR_DISTANCE, MAX_AIR_DISTANCE)

	fun stepAirDistance(distance: Int, steps: Int): Int = clampAirDistance(distance + steps)

	fun clampSpeed(speed: Double): Double = if (speed.isNaN()) DEFAULT_SPEED else speed.coerceIn(MIN_SPEED, MAX_SPEED)

	/** Speed after [steps] scroll notches; positive steps are faster. */
	fun stepSpeed(speed: Double, steps: Int): Double = clampSpeed(clampSpeed(speed) * SPEED_STEP_FACTOR.pow(steps))

	/** Radius the camera may fly away from the player for an effective render distance in chunks. */
	fun maxCameraDistance(renderDistanceChunks: Int): Double =
		(renderDistanceChunks * 16.0).coerceIn(MIN_CAMERA_DISTANCE, MAX_CAMERA_DISTANCE)

	/** Scale (0..1] that pulls an offset of length sqrt(lengthSquared) back onto a sphere of [radius]. */
	fun sphereScale(lengthSquared: Double, radius: Double): Double {
		if (lengthSquared <= radius * radius) return 1.0
		return radius / sqrt(lengthSquared)
	}

	private fun boundaryDistance(origin: Double, block: Int, direction: Double): Double = when {
		direction > 0.0 -> (block + 1 - origin) / direction
		direction < 0.0 -> (origin - block) / -direction
		else -> Double.POSITIVE_INFINITY
	}

	private const val DEG_TO_RAD = Math.PI / 180.0
}
