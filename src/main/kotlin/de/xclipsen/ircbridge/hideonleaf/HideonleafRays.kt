package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.CLEARANCE_BLOCK
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.ETHER_PASS
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.NO_TARGET
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.PASSABLE
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.SUPPORT
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.TALL
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.UNKNOWN
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sqrt

/** Block-based ray models for etherwarp, instant transmission, line of sight and standing checks. */
internal object HideonleafRays {
	const val NONE = Long.MIN_VALUE
	const val SNEAK_EYE_HEIGHT = 1.27
	const val STAND_EYE_HEIGHT = 1.62

	/** Precomputed etherwarp fan: pitch -90..90 in 7° steps, yaw in 6°/cos(pitch) steps. */
	val FAN: List<FanRay> = buildFan()

	class FanRay(val yaw: Float, val pitch: Float, val dx: Double, val dy: Double, val dz: Double) {
		private val horizontal = sqrt(dx * dx + dz * dz)
		val hx = if (horizontal > 1.0E-6) dx / horizontal else 0.0
		val hz = if (horizontal > 1.0E-6) dz / horizontal else 0.0
	}

	/** Look vector exactly as the client computes it from float rotations. */
	fun look(yaw: Float, pitch: Float): DoubleArray {
		val pitchRad = pitch * (Math.PI.toFloat() / 180.0f)
		val yawRad = -yaw * (Math.PI.toFloat() / 180.0f)
		val yawCos = kotlin.math.cos(yawRad)
		val yawSin = kotlin.math.sin(yawRad)
		val pitchCos = kotlin.math.cos(pitchRad)
		val pitchSin = kotlin.math.sin(pitchRad)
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
	 * Hypixel-style etherwarp ray: the first block the ray does not pass is the target, valid only when it is not an
	 * interactable block and its two landing cells are free. Unknown cells invalidate the ray. Returns the packed
	 * target position or [NONE].
	 */
	fun etherwarpTarget(cells: HideonleafCells, x0: Double, y0: Double, z0: Double, dx: Double, dy: Double, dz: Double, range: Double): Long {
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
			if (flags and UNKNOWN != 0) return NONE
			if (flags and ETHER_PASS == 0) {
				if (flags and NO_TARGET != 0) return NONE
				val feetY = y + if (flags and TALL != 0) 2 else 1
				val clearance = cells.flags(x, feetY, z) or cells.flags(x, feetY + 1, z)
				if (clearance and (CLEARANCE_BLOCK or UNKNOWN) != 0) return NONE
				return BlockPos.asLong(x, y, z)
			}
			if (x == endX && y == endY && z == endZ) return NONE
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
		return NONE
	}

	/** Feet cell after an etherwarp onto [target]. */
	fun etherwarpLanding(cells: HideonleafCells, target: Long): Long {
		val x = BlockPos.getX(target)
		val y = BlockPos.getY(target)
		val z = BlockPos.getZ(target)
		val tall = cells.flags(x, y, z) and TALL != 0
		return BlockPos.asLong(x, y + if (tall) 2 else 1, z)
	}

	/**
	 * Finds a rotation from the eye whose etherwarp ray hits exactly [target], trying points on the faces turned
	 * towards the eye (top face first). Returns yaw/pitch or null.
	 */
	fun aimAt(cells: HideonleafCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double): FloatArray? {
		val tx = BlockPos.getX(target)
		val ty = BlockPos.getY(target)
		val tz = BlockPos.getZ(target)
		val cx = tx + 0.5 - eyeX
		val cy = ty + 0.5 - eyeY
		val cz = tz + 0.5 - eyeZ
		if (cx * cx + cy * cy + cz * cz > (range + 1.5) * (range + 1.5)) return null
		for (face in FACES) {
			// Only faces turned towards the eye can be hit first.
			val faceCenterX = tx + 0.5 + face.nx * 0.5
			val faceCenterY = ty + 0.5 + face.ny * 0.5
			val faceCenterZ = tz + 0.5 + face.nz * 0.5
			if ((eyeX - faceCenterX) * face.nx + (eyeY - faceCenterY) * face.ny + (eyeZ - faceCenterZ) * face.nz <= 0.0) continue
			for (point in face.points) {
				val rotation = rotationTo(eyeX, eyeY, eyeZ, tx + point[0], ty + point[1], tz + point[2])
				val direction = look(rotation[0], rotation[1])
				if (etherwarpTarget(cells, eyeX, eyeY, eyeZ, direction[0], direction[1], direction[2], range) == target) {
					return rotation
				}
			}
		}
		return null
	}

	/** Standing y after falling from (x, y, z), or null when the fall hits something odd or unknown. */
	fun settle(cells: HideonleafCells, x: Int, y: Int, z: Int, maxFall: Int = MAX_SETTLE_FALL): Int? {
		var feetY = y
		repeat(maxFall + 1) {
			val feet = cells.flags(x, feetY, z)
			val head = cells.flags(x, feetY + 1, z)
			if ((feet or head) and UNKNOWN != 0) return null
			if (feet and PASSABLE == 0 || head and PASSABLE == 0) return null
			val below = cells.flags(x, feetY - 1, z)
			if (below and UNKNOWN != 0) return null
			if (below and SUPPORT != 0) return feetY
			if (below and PASSABLE == 0) return null
			feetY--
		}
		return null
	}

	fun isStandable(cells: HideonleafCells, x: Int, y: Int, z: Int): Boolean {
		val feet = cells.flags(x, y, z)
		val head = cells.flags(x, y + 1, z)
		val below = cells.flags(x, y - 1, z)
		if ((feet or head or below) and UNKNOWN != 0) return false
		return feet and PASSABLE != 0 && head and PASSABLE != 0 && below and SUPPORT != 0
	}

	/** True when the straight line between the two points only crosses ray-passable cells (end cells excluded). */
	fun lineOfSight(cells: HideonleafCells, x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): Boolean {
		val dx = x1 - x0
		val dy = y1 - y0
		val dz = z1 - z0
		val length = sqrt(dx * dx + dy * dy + dz * dz)
		if (length < 1.0E-6) return true
		val steps = (length * 4).toInt().coerceAtLeast(1)
		val endX = floor(x1).toInt()
		val endY = floor(y1).toInt()
		val endZ = floor(z1).toInt()
		var lastX = Int.MIN_VALUE
		var lastY = Int.MIN_VALUE
		var lastZ = Int.MIN_VALUE
		for (step in 1 until steps) {
			val t = step.toDouble() / steps
			val x = floor(x0 + dx * t).toInt()
			val y = floor(y0 + dy * t).toInt()
			val z = floor(z0 + dz * t).toInt()
			if (x == lastX && y == lastY && z == lastZ) continue
			lastX = x
			lastY = y
			lastZ = z
			if (x == endX && y == endY && z == endZ) return true
			val flags = cells.flags(x, y, z)
			if (flags and UNKNOWN != 0) return false
			if (flags and ETHER_PASS == 0 && flags and PASSABLE == 0) return false
		}
		return true
	}

	/** Live client-level cells for re-validation on the client thread; unloaded chunks read as unknown. */
	fun levelCells(level: ClientLevel): HideonleafCells {
		val mutable = BlockPos.MutableBlockPos()
		return HideonleafCells { x, y, z ->
			if (y < level.minY) {
				HideonleafBlocks.UNKNOWN_INFO
			} else if (y > level.maxY) {
				HideonleafBlocks.info(0)
			} else if (!level.hasChunk(x shr 4, z shr 4)) {
				HideonleafBlocks.UNKNOWN_INFO
			} else {
				HideonleafBlocks.info(level.getBlockState(mutable.set(x, y, z)))
			}
		}
	}

	private class Face(val nx: Int, val ny: Int, val nz: Int, val points: List<DoubleArray>)

	private val FACES: List<Face> = run {
		val low = 0.2
		val high = 0.8
		fun points(axis: Int, value: Double): List<DoubleArray> {
			val grid = listOf(0.5 to 0.5, low to low, low to high, high to low, high to high)
			return grid.map { (a, b) ->
				when (axis) {
					0 -> doubleArrayOf(value, a, b)
					1 -> doubleArrayOf(a, value, b)
					else -> doubleArrayOf(a, b, value)
				}
			}
		}
		listOf(
			Face(0, 1, 0, points(1, 0.999)),
			Face(1, 0, 0, points(0, 0.999)),
			Face(-1, 0, 0, points(0, 0.001)),
			Face(0, 0, 1, points(2, 0.999)),
			Face(0, 0, -1, points(2, 0.001)),
			Face(0, -1, 0, points(1, 0.001)),
		)
	}

	private fun buildFan(): List<FanRay> {
		val rays = ArrayList<FanRay>(1200)
		var pitch = -90
		while (pitch <= 90) {
			val cos = cos(Math.toRadians(pitch.toDouble()))
			if (cos < 0.01) {
				val direction = look(0.0f, pitch.toFloat())
				rays += FanRay(0.0f, pitch.toFloat(), direction[0], direction[1], direction[2])
			} else {
				val yawStep = (6.0 / cos).coerceAtMost(180.0)
				var yaw = -180.0
				while (yaw < 180.0) {
					val direction = look(yaw.toFloat(), pitch.toFloat())
					rays += FanRay(yaw.toFloat(), pitch.toFloat(), direction[0], direction[1], direction[2])
					yaw += yawStep
				}
			}
			pitch += if (pitch < 90 && pitch + 7 > 90) 90 - pitch else 7
		}
		return rays
	}

	private const val MAX_RAY_STEPS = 1000
	private const val MAX_SETTLE_FALL = 24
}
