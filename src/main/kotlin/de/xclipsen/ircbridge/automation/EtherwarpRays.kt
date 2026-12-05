package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.WarpBlocks.CLEARANCE_BLOCK
import de.xclipsen.ircbridge.automation.WarpBlocks.ETHER_PASS
import de.xclipsen.ircbridge.automation.WarpBlocks.NO_TARGET
import de.xclipsen.ircbridge.automation.WarpBlocks.TALL
import de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * Hypixel etherwarp ray model shared by the Hideonleaf bot and the etherwarp waypoint assist: the server's look
 * vector, the voxel walk that picks the etherwarp target, and robust aim points that hit an exact target block.
 */
internal object EtherwarpRays {
	const val NONE = Long.MIN_VALUE
	const val SNEAK_EYE_HEIGHT = 1.27
	const val STAND_EYE_HEIGHT = 1.62

	/**
	 * Look vector exactly as the server (and the sim) computes `lookAngle` for a click: the server stores the rotation
	 * as `wrapDegrees(yaw) % 360` and `clamp(wrapDegrees(pitch), -90, 90) % 360`, and `Entity.calculateViewVector`
	 * uses float radians and Mth's 65536-entry sine table, not exact sine.
	 */
	fun look(yaw: Float, pitch: Float): DoubleArray {
		val serverYaw = Mth.wrapDegrees(yaw) % 360.0f
		val serverPitch = Mth.clamp(Mth.wrapDegrees(pitch), -90.0f, 90.0f) % 360.0f
		val pitchRad = serverPitch * DEG_TO_RAD
		val yawRad = -serverYaw * DEG_TO_RAD
		val yawCos = Mth.cos(yawRad.toDouble())
		val yawSin = Mth.sin(yawRad.toDouble())
		val pitchCos = Mth.cos(pitchRad.toDouble())
		val pitchSin = Mth.sin(pitchRad.toDouble())
		return doubleArrayOf((yawSin * pitchCos).toDouble(), (-pitchSin).toDouble(), (yawCos * pitchCos).toDouble())
	}

	/** Absolute yaw (unwrapped range -180..180) and pitch from [fromX..] towards [toX..]. */
	fun rotationTo(fromX: Double, fromY: Double, fromZ: Double, toX: Double, toY: Double, toZ: Double): FloatArray {
		val dx = toX - fromX
		val dy = toY - fromY
		val dz = toZ - fromZ
		val length = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1.0E-9)
		val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
		val pitch = Math.toDegrees(-asin((dy / length).coerceIn(-1.0, 1.0))).toFloat()
		return floatArrayOf(yaw, pitch)
	}

	/**
	 * Hypixel-style etherwarp ray (the sim's `traceEtherwarp`): the first block the ray does not pass is the target,
	 * valid only when its two landing cells are free. The bot additionally never targets interactable blocks. Unknown
	 * cells invalidate the ray. Returns the packed target position or [NONE].
	 */
	fun etherwarpTarget(cells: WarpCells, x0: Double, y0: Double, z0: Double, dx: Double, dy: Double, dz: Double, range: Double): Long =
		traceEtherwarp(cells, x0, y0, z0, dx, dy, dz, range) { status, x, y, z ->
			if (status == RAY_TARGET) BlockPos.asLong(x, y, z) else NONE
		}

	/**
	 * Integer DDA voxel walk from the sim's `traceEtherwarp` (same start cell, end cell and tie-breaking); calls
	 * [result] once with a RAY_* status and the deciding cell.
	 */
	internal inline fun <T> traceEtherwarp(
		cells: WarpCells,
		x0: Double,
		y0: Double,
		z0: Double,
		dx: Double,
		dy: Double,
		dz: Double,
		range: Double,
		result: (status: Int, x: Int, y: Int, z: Int) -> T,
	): T {
		val x1 = x0 + dx * range
		val y1 = y0 + dy * range
		val z1 = z0 + dz * range
		var x = floor(x0).toInt()
		var y = floor(y0).toInt()
		var z = floor(z0).toInt()
		val endX = floor(x1).toInt()
		val endY = floor(y1).toInt()
		val endZ = floor(z1).toInt()
		val dirX = x1 - x0
		val dirY = y1 - y0
		val dirZ = z1 - z0
		val stepX = sign(dirX).toInt()
		val stepY = sign(dirY).toInt()
		val stepZ = sign(dirZ).toInt()
		val invX = if (dirX != 0.0) 1.0 / dirX else Double.MAX_VALUE
		val invY = if (dirY != 0.0) 1.0 / dirY else Double.MAX_VALUE
		val invZ = if (dirZ != 0.0) 1.0 / dirZ else Double.MAX_VALUE
		val deltaX = abs(invX * stepX)
		val deltaY = abs(invY * stepY)
		val deltaZ = abs(invZ * stepZ)
		var maxX = abs((x + max(stepX, 0) - x0) * invX)
		var maxY = abs((y + max(stepY, 0) - y0) * invY)
		var maxZ = abs((z + max(stepZ, 0) - z0) * invZ)

		repeat(MAX_RAY_STEPS) {
			val flags = cells.flags(x, y, z)
			if (flags and UNKNOWN != 0) return result(RAY_UNKNOWN, x, y, z)
			if (flags and ETHER_PASS == 0) {
				val feetY = y + if (flags and TALL != 0) 2 else 1
				val feet = cells.flags(x, feetY, z)
				if (feet and UNKNOWN != 0) return result(RAY_UNKNOWN, x, feetY, z)
				val head = cells.flags(x, feetY + 1, z)
				if (head and UNKNOWN != 0) return result(RAY_UNKNOWN, x, feetY + 1, z)
				if ((feet or head) and CLEARANCE_BLOCK != 0) return result(RAY_BLOCKED, x, y, z)
				if (flags and NO_TARGET != 0) return result(RAY_INTERACTABLE, x, y, z)
				return result(RAY_TARGET, x, y, z)
			}
			if (x == endX && y == endY && z == endZ) return result(RAY_NO_SOLID, x, y, z)
			when {
				maxX <= maxY && maxX <= maxZ -> {
					maxX += deltaX
					x += stepX
				}
				maxY <= maxZ -> {
					maxY += deltaY
					y += stepY
				}
				else -> {
					maxZ += deltaZ
					z += stepZ
				}
			}
		}
		return result(RAY_GAVE_UP, x, y, z)
	}

	/** Feet cell after an etherwarp onto [target]. */
	fun etherwarpLanding(cells: WarpCells, target: Long): Long {
		val x = BlockPos.getX(target)
		val y = BlockPos.getY(target)
		val z = BlockPos.getZ(target)
		val tall = cells.flags(x, y, z) and TALL != 0
		return BlockPos.asLong(x, y + if (tall) 2 else 1, z)
	}

	/**
	 * Finds a rotation from the eye whose etherwarp ray hits exactly [target], trying points on the faces turned
	 * towards the eye (top face first). Prefers a rotation whose neighbours a few centimetres off at the target still hit
	 * it, so tiny rotation or position differences on the server cannot miss; otherwise the first exact hit.
	 * A non-zero [vary] seed first tries a few robust points scattered around the centre of the first face turned
	 * towards the eye (the same seed gives the same point), so hand-made aims are not always dead centre.
	 * Returns yaw/pitch or null.
	 */
	fun aimAt(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double, vary: Long = 0L): FloatArray? {
		val tx = BlockPos.getX(target)
		val ty = BlockPos.getY(target)
		val tz = BlockPos.getZ(target)
		val cx = tx + 0.5 - eyeX
		val cy = ty + 0.5 - eyeY
		val cz = tz + 0.5 - eyeZ
		val centerDistance = sqrt(cx * cx + cy * cy + cz * cz)
		if (centerDistance > range + 1.5) return null
		val margin = Math.toDegrees(AIM_MARGIN_BLOCKS / centerDistance.coerceAtLeast(1.0)).toFloat()
			.coerceIn(MIN_AIM_MARGIN_DEG, MAX_AIM_MARGIN_DEG)
		var fallback: FloatArray? = null
		if (vary != 0L) {
			val face = FACES.firstOrNull { facesEye(it, tx, ty, tz, eyeX, eyeY, eyeZ) }
			if (face != null) {
				val random = java.util.Random(vary)
				repeat(VARIED_AIM_POINTS) {
					// Triangular around the centre: mostly near it, rarely towards the edges of the inner half.
					val a = 0.5 + (random.nextDouble() + random.nextDouble() - 1.0) * VARIED_AIM_SPREAD
					val b = 0.5 + (random.nextDouble() + random.nextDouble() - 1.0) * VARIED_AIM_SPREAD
					val point = face.at(a, b)
					val rotation = rotationTo(eyeX, eyeY, eyeZ, tx + point[0], ty + point[1], tz + point[2])
					if (hitsTarget(cells, eyeX, eyeY, eyeZ, rotation[0], rotation[1], target, range) &&
						robust(cells, eyeX, eyeY, eyeZ, rotation[0], rotation[1], margin, target, range)
					) return rotation
				}
			}
		}
		for (face in FACES) {
			// Only faces turned towards the eye can be hit first.
			if (!facesEye(face, tx, ty, tz, eyeX, eyeY, eyeZ)) continue
			for (point in face.points) {
				val rotation = rotationTo(eyeX, eyeY, eyeZ, tx + point[0], ty + point[1], tz + point[2])
				val yaw = rotation[0]
				val pitch = rotation[1]
				if (!hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, pitch, target, range)) continue
				if (robust(cells, eyeX, eyeY, eyeZ, yaw, pitch, margin, target, range)) return rotation
				if (fallback == null) fallback = rotation
			}
		}
		return fallback
	}

	private fun facesEye(face: Face, tx: Int, ty: Int, tz: Int, eyeX: Double, eyeY: Double, eyeZ: Double): Boolean {
		val faceCenterX = tx + 0.5 + face.nx * 0.5
		val faceCenterY = ty + 0.5 + face.ny * 0.5
		val faceCenterZ = tz + 0.5 + face.nz * 0.5
		return (eyeX - faceCenterX) * face.nx + (eyeY - faceCenterY) * face.ny + (eyeZ - faceCenterZ) * face.nz > 0.0
	}

	/** The rotation's neighbours [margin] degrees off in yaw and pitch still hit [target]. */
	private fun robust(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, margin: Float, target: Long, range: Double,
	): Boolean =
		hitsTarget(cells, eyeX, eyeY, eyeZ, yaw + margin, pitch, target, range) &&
			hitsTarget(cells, eyeX, eyeY, eyeZ, yaw - margin, pitch, target, range) &&
			hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, (pitch + margin).coerceAtMost(90.0f), target, range) &&
			hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, (pitch - margin).coerceAtLeast(-90.0f), target, range)

	private fun hitsTarget(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, target: Long, range: Double): Boolean {
		val direction = look(yaw, pitch)
		return etherwarpTarget(cells, eyeX, eyeY, eyeZ, direction[0], direction[1], direction[2], range) == target
	}

	/** Live client-level cells for re-validation on the client thread; unloaded chunks read as unknown. */
	fun levelCells(level: ClientLevel): WarpCells {
		val mutable = BlockPos.MutableBlockPos()
		return WarpCells { x, y, z ->
			if (y < level.minY) {
				WarpBlocks.UNKNOWN_INFO
			} else if (y > level.maxY) {
				WarpBlocks.info(0)
			} else if (!level.hasChunk(x shr 4, z shr 4)) {
				WarpBlocks.UNKNOWN_INFO
			} else {
				WarpBlocks.info(level.getBlockState(mutable.set(x, y, z)))
			}
		}
	}

	/** A block face: its normal, the axis it lies across at [value], and the fixed aim points tried on it. */
	private class Face(val nx: Int, val ny: Int, val nz: Int, val axis: Int, val value: Double) {
		/** The face point at in-face coordinates [a], [b] (0..1). */
		fun at(a: Double, b: Double): DoubleArray = when (axis) {
			0 -> doubleArrayOf(value, a, b)
			1 -> doubleArrayOf(a, value, b)
			else -> doubleArrayOf(a, b, value)
		}

		val points: List<DoubleArray> = listOf(0.5 to 0.5, LOW to LOW, LOW to HIGH, HIGH to LOW, HIGH to HIGH).map { (a, b) -> at(a, b) }

		private companion object {
			const val LOW = 0.2
			const val HIGH = 0.8
		}
	}

	private val FACES: List<Face> = listOf(
		Face(0, 1, 0, 1, 0.999),
		Face(1, 0, 0, 0, 0.999),
		Face(-1, 0, 0, 0, 0.001),
		Face(0, 0, 1, 2, 0.999),
		Face(0, 0, -1, 2, 0.001),
		Face(0, -1, 0, 1, 0.001),
	)

	/** `(float) (Math.PI / 180.0)` as in `Entity.calculateViewVector`. */
	private const val DEG_TO_RAD = (Math.PI / 180.0).toFloat()
	internal const val MAX_RAY_STEPS = 1000
	internal const val RAY_TARGET = 0
	internal const val RAY_BLOCKED = 1
	internal const val RAY_INTERACTABLE = 2
	internal const val RAY_UNKNOWN = 3
	internal const val RAY_NO_SOLID = 4
	internal const val RAY_GAVE_UP = 5
	/** Sideways slack at the target that a chosen etherwarp aim must tolerate. */
	private const val AIM_MARGIN_BLOCKS = 0.04

	/** Varied aims: random points tried before the fixed grid, at most this far from the face centre per axis. */
	private const val VARIED_AIM_POINTS = 2
	private const val VARIED_AIM_SPREAD = 0.25
	private const val MIN_AIM_MARGIN_DEG = 0.02f
	private const val MAX_AIM_MARGIN_DEG = 0.5f
}
