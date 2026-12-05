package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.CLEARANCE_BLOCK
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.ETHER_PASS
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.NO_TARGET
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.PASSABLE
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.SUPPORT
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.TALL
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.UNKNOWN
import de.xclipsen.ircbridge.hideonleaf.HideonleafBlocks.WATER
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import java.util.Locale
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
	/** [edgeColumns] result: a neighbour column without any known block to stop a fall. */
	const val VOID_EDGE = -1

	/** Precomputed etherwarp fan: pitch -90..90 in 7° steps, yaw in 6°/cos(pitch) steps. */
	val FAN: List<FanRay> = buildFan(7, 6.0)

	/**
	 * Coarse fan for planner nodes after the start (pitch 10°, yaw 10°/cos(pitch), about 40 % of [FAN]): goal-directed
	 * and vantage rays cover the long hops there, the fan only has to find stepping stones.
	 */
	val COARSE_FAN: List<FanRay> = buildFan(10, 10.0)

	class FanRay(val yaw: Float, val pitch: Float, val dx: Double, val dy: Double, val dz: Double) {
		private val horizontal = sqrt(dx * dx + dz * dz)
		val hx = if (horizontal > 1.0E-6) dx / horizontal else 0.0
		val hz = if (horizontal > 1.0E-6) dz / horizontal else 0.0
	}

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
	fun etherwarpTarget(cells: HideonleafCells, x0: Double, y0: Double, z0: Double, dx: Double, dy: Double, dz: Double, range: Double): Long =
		traceEtherwarp(cells, x0, y0, z0, dx, dy, dz, range) { status, x, y, z ->
			if (status == RAY_TARGET) BlockPos.asLong(x, y, z) else NONE
		}

	/**
	 * Debug self-check: the etherwarp outcome of a click from the eye with the given rotation, worded like the sim's
	 * log ("hit x,y,z <block> d=… landing …", or the sim-like failure reason), followed by the inputs.
	 */
	fun describeEtherwarp(cells: HideonleafCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, range: Double): String {
		val direction = look(yaw, pitch)
		val context = "eye ${vec(eyeX, eyeY, eyeZ)} yaw ${fmt(Mth.wrapDegrees(yaw).toDouble(), 2)} pitch ${fmt(pitch.toDouble(), 2)} " +
			"range ${fmt(range, 0)}"
		val outcome = traceEtherwarp(cells, eyeX, eyeY, eyeZ, direction[0], direction[1], direction[2], range) { status, x, y, z ->
			val info = cells.info(x, y, z)
			val distance = fmt(distance(eyeX, eyeY, eyeZ, x + 0.5, y + 0.5, z + 0.5), 2)
			val feetY = y + if (info.flags and TALL != 0) 2 else 1
			when (status) {
				RAY_TARGET -> "hit $x,$y,$z ${info.name} d=$distance landing ${vec(x + 0.5, feetY.toDouble(), z + 0.5)}"
				RAY_BLOCKED -> "Blocked: hit $x,$y,$z ${info.name} d=$distance, feet ${cells.info(x, feetY, z).name} " +
					"head ${cells.info(x, feetY + 1, z).name}"
				RAY_INTERACTABLE -> "bot skips interactable target $x,$y,$z ${info.name} d=$distance " +
					"(server would land at ${vec(x + 0.5, feetY.toDouble(), z + 0.5)})"
				RAY_UNKNOWN -> "unknown cell at $x,$y,$z d=$distance (not captured or unloaded)"
				RAY_NO_SOLID -> "NoTarget: ray ended at $x,$y,$z (${info.name}) after ${fmt(range, 1)} blocks without a solid block"
				else -> "NoTarget: ray gave up after $MAX_RAY_STEPS voxels"
			}
		}
		return "$outcome | $context"
	}

	/**
	 * Integer DDA voxel walk from the sim's `traceEtherwarp` (same start cell, end cell and tie-breaking); calls
	 * [result] once with a RAY_* status and the deciding cell.
	 */
	private inline fun <T> traceEtherwarp(
		cells: HideonleafCells,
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
	fun etherwarpLanding(cells: HideonleafCells, target: Long): Long {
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
	fun aimAt(cells: HideonleafCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double, vary: Long = 0L): FloatArray? {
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
		cells: HideonleafCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, margin: Float, target: Long, range: Double,
	): Boolean =
		hitsTarget(cells, eyeX, eyeY, eyeZ, yaw + margin, pitch, target, range) &&
			hitsTarget(cells, eyeX, eyeY, eyeZ, yaw - margin, pitch, target, range) &&
			hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, (pitch + margin).coerceAtMost(90.0f), target, range) &&
			hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, (pitch - margin).coerceAtLeast(-90.0f), target, range)

	private fun hitsTarget(cells: HideonleafCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, target: Long, range: Double): Boolean {
		val direction = look(yaw, pitch)
		return etherwarpTarget(cells, eyeX, eyeY, eyeZ, direction[0], direction[1], direction[2], range) == target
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

	/** Neither the feet nor the head cell holds water (a wet landing makes the player swim and stalls every aim). */
	fun isDry(cells: HideonleafCells, x: Int, y: Int, z: Int): Boolean =
		(cells.flags(x, y, z) or cells.flags(x, y + 1, z)) and WATER == 0

	/**
	 * Edge check around a player standing in feet cell (x, [standY], z): for each of the 8 neighbour columns, finds the
	 * first known block that stops a fall (support or a tall wall) from the head cell down to [voidDepth] below the
	 * floor. Returns [VOID_EDGE] when a column has none at all (a void gap or unknown cells right beside the landing),
	 * otherwise the number of columns whose stop lies deeper than [edgeDepth] below the floor (a cliff edge).
	 */
	fun edgeColumns(cells: HideonleafCells, x: Int, standY: Int, z: Int, edgeDepth: Int, voidDepth: Int): Int {
		var edges = 0
		for (dx in -1..1) {
			for (dz in -1..1) {
				if (dx == 0 && dz == 0) continue
				val depth = stopDepth(cells, x + dx, standY, z + dz, voidDepth)
				if (depth == Int.MAX_VALUE) return VOID_EDGE
				if (depth > edgeDepth) edges++
			}
		}
		return edges
	}

	/** Cells below the floor of [standY] to the first known fall-stopping block in column (x, z), or Int.MAX_VALUE. */
	private fun stopDepth(cells: HideonleafCells, x: Int, standY: Int, z: Int, maxDepth: Int): Int {
		var y = standY + 1
		val bottom = standY - 1 - maxDepth
		while (y >= bottom) {
			val flags = cells.flags(x, y, z)
			if (flags and UNKNOWN != 0) return Int.MAX_VALUE
			if (flags and (SUPPORT or TALL) != 0) return standY - 1 - y
			y--
		}
		return Int.MAX_VALUE
	}

	/**
	 * True when a known fall-stopping block lies within [depth] cells below feet at ([x], [y], [z]) under any corner of
	 * a 0.6-wide body (or in the feet cell itself).
	 */
	fun supportBelow(cells: HideonleafCells, x: Double, y: Double, z: Double, depth: Int): Boolean {
		val top = floor(y).toInt()
		val minX = floor(x - BODY_HALF_WIDTH).toInt()
		val maxX = floor(x + BODY_HALF_WIDTH).toInt()
		val minZ = floor(z - BODY_HALF_WIDTH).toInt()
		val maxZ = floor(z + BODY_HALF_WIDTH).toInt()
		for (bx in minX..maxX) {
			for (bz in minZ..maxZ) {
				var cy = top
				while (cy >= top - depth) {
					val flags = cells.flags(bx, cy, bz)
					if (flags and UNKNOWN != 0) break
					if (flags and (SUPPORT or TALL) != 0) return true
					cy--
				}
			}
		}
		return false
	}

	/**
	 * Real feet height of a player standing in feet cell (x, y, z): on the collision top of the block below (a bottom
	 * slab gives y - 0.5, mud y - 0.125) or on a thin passable layer in the feet cell itself (carpet, snow layer).
	 * Planner, bot and debug output must all use this instead of the integer cell y, or every eye-based prediction
	 * from a slab is half a block off.
	 */
	fun feetY(cells: HideonleafCells, x: Int, y: Int, z: Int): Double {
		val below = cells.info(x, y - 1, z)
		val support = if (below.flags and SUPPORT != 0) below.top.coerceIn(0.0, 1.0) else 1.0
		val layer = cells.info(x, y, z).let { if (it.flags and PASSABLE != 0) it.top.coerceIn(0.0, 1.0) else 0.0 }
		return max(y - 1 + support, y + layer)
	}

	/** [feetY] of a packed feet cell. */
	fun feetY(cells: HideonleafCells, cell: Long): Double = feetY(cells, BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/**
	 * Feet cell of a player whose feet are at (x, y, z): the cell containing the feet, or the one above when the feet
	 * rest inside the top part of a non-passable block (standing on a bottom slab at 138.5 is cell 139, not the slab).
	 */
	fun feetCell(cells: HideonleafCells, x: Double, y: Double, z: Double): Long {
		val bx = floor(x).toInt()
		val by = floor(y + FEET_EPSILON).toInt()
		val bz = floor(z).toInt()
		val flags = cells.flags(bx, by, bz)
		val inside = flags and UNKNOWN == 0 && flags and PASSABLE == 0
		return BlockPos.asLong(bx, if (inside) by + 1 else by, bz)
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

	private fun buildFan(pitchStep: Int, yawDegrees: Double): List<FanRay> {
		val rays = ArrayList<FanRay>(1200)
		var pitch = -90
		while (pitch <= 90) {
			val cos = cos(Math.toRadians(pitch.toDouble()))
			if (cos < 0.01) {
				val direction = look(0.0f, pitch.toFloat())
				rays += FanRay(0.0f, pitch.toFloat(), direction[0], direction[1], direction[2])
			} else {
				val yawStep = (yawDegrees / cos).coerceAtMost(180.0)
				var yaw = -180.0
				while (yaw < 180.0) {
					val direction = look(yaw.toFloat(), pitch.toFloat())
					rays += FanRay(yaw.toFloat(), pitch.toFloat(), direction[0], direction[1], direction[2])
					yaw += yawStep
				}
			}
			pitch += if (pitch < 90 && pitch + pitchStep > 90) 90 - pitch else pitchStep
		}
		return rays
	}

	private fun distance(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): Double {
		val dx = x1 - x0
		val dy = y1 - y0
		val dz = z1 - z0
		return sqrt(dx * dx + dy * dy + dz * dz)
	}

	private fun fmt(value: Double, decimals: Int): String = String.format(Locale.ROOT, "%.${decimals}f", value)

	private fun vec(x: Double, y: Double, z: Double): String = "(${fmt(x, 2)}, ${fmt(y, 2)}, ${fmt(z, 2)})"

	/** `(float) (Math.PI / 180.0)` as in `Entity.calculateViewVector`. */
	private const val DEG_TO_RAD = (Math.PI / 180.0).toFloat()
	private const val MAX_RAY_STEPS = 1000
	private const val MAX_SETTLE_FALL = 24
	private const val FEET_EPSILON = 1.0E-3
	/** Slightly under the player's 0.3 half width, so a body flush against a wall does not count that wall's column. */
	private const val BODY_HALF_WIDTH = 0.299
	private const val RAY_TARGET = 0
	private const val RAY_BLOCKED = 1
	private const val RAY_INTERACTABLE = 2
	private const val RAY_UNKNOWN = 3
	private const val RAY_NO_SOLID = 4
	private const val RAY_GAVE_UP = 5
	/** Sideways slack at the target that a chosen etherwarp aim must tolerate. */
	private const val AIM_MARGIN_BLOCKS = 0.04

	/** Varied aims: random points tried before the fixed grid, at most this far from the face centre per axis. */
	private const val VARIED_AIM_POINTS = 2
	private const val VARIED_AIM_SPREAD = 0.25
	private const val MIN_AIM_MARGIN_DEG = 0.02f
	private const val MAX_AIM_MARGIN_DEG = 0.5f
}
