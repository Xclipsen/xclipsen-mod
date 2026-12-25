package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.WarpBlocks.CLEARANCE_BLOCK
import de.xclipsen.ircbridge.automation.WarpBlocks.ETHER_PASS
import de.xclipsen.ircbridge.automation.WarpBlocks.NO_TARGET
import de.xclipsen.ircbridge.automation.WarpBlocks.TALL
import de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.level.chunk.LevelChunk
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
		val out = DoubleArray(3)
		lookInto(yaw, pitch, out)
		return out
	}

	/** [look] written into [out] (x, y, z), for hot loops that must not allocate. */
	fun lookInto(yaw: Float, pitch: Float, out: DoubleArray) {
		val serverYaw = Mth.wrapDegrees(yaw) % 360.0f
		val serverPitch = Mth.clamp(Mth.wrapDegrees(pitch), -90.0f, 90.0f) % 360.0f
		val pitchRad = serverPitch * DEG_TO_RAD
		val yawRad = -serverYaw * DEG_TO_RAD
		val yawCos = Mth.cos(yawRad.toDouble())
		val yawSin = Mth.sin(yawRad.toDouble())
		val pitchCos = Mth.cos(pitchRad.toDouble())
		val pitchSin = Mth.sin(pitchRad.toDouble())
		out[0] = (yawSin * pitchCos).toDouble()
		out[1] = (-pitchSin).toDouble()
		out[2] = (yawCos * pitchCos).toDouble()
	}

	/** Absolute yaw (unwrapped range -180..180) and pitch from [fromX..] towards [toX..]. */
	fun rotationTo(fromX: Double, fromY: Double, fromZ: Double, toX: Double, toY: Double, toZ: Double): FloatArray {
		val dx = toX - fromX
		val dy = toY - fromY
		val dz = toZ - fromZ
		return floatArrayOf(yawOf(dx, dz), pitchOf(dx, dy, dz))
	}

	/** The yaw half of [rotationTo] for the offset ([dx], [dz]). */
	fun yawOf(dx: Double, dz: Double): Float = Math.toDegrees(atan2(-dx, dz)).toFloat()

	/** The pitch half of [rotationTo] for the offset ([dx], [dy], [dz]). */
	fun pitchOf(dx: Double, dy: Double, dz: Double): Float {
		val length = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1.0E-9)
		return Math.toDegrees(-asin((dy / length).coerceIn(-1.0, 1.0))).toFloat()
	}

	/**
	 * Hypixel-style etherwarp ray (the sim's `traceEtherwarp`): the first block the ray does not pass is the target,
	 * valid only when its two landing cells are free. The bot additionally never targets interactable blocks, and never
	 * aims through one within [USE_REACH] of the eye: the crosshair would be on it and the use click would interact with
	 * it (an open fence gate closes) instead of using the AOTV. Unknown cells invalidate the ray. Returns the packed
	 * target position or [NONE].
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
			// An open fence gate, button or lever the ray passes within reach takes the use click: no etherwarp happens.
			if (flags and NO_TARGET != 0 && withinUseReach(x0, y0, z0, x, y, z)) return result(RAY_INTERACTABLE, x, y, z)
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

	/** Whether the nearest point of cell ([x], [y], [z]) is within [USE_REACH] of the eye ([eyeX], [eyeY], [eyeZ]). */
	internal fun withinUseReach(eyeX: Double, eyeY: Double, eyeZ: Double, x: Int, y: Int, z: Int): Boolean {
		val dx = eyeX - eyeX.coerceIn(x.toDouble(), x + 1.0)
		val dy = eyeY - eyeY.coerceIn(y.toDouble(), y + 1.0)
		val dz = eyeZ - eyeZ.coerceIn(z.toDouble(), z + 1.0)
		return dx * dx + dy * dy + dz * dz <= USE_REACH * USE_REACH
	}

	/**
	 * Whether a use click looking from the eye ([eyeX], [eyeY], [eyeZ]) along the unit direction ([dx], [dy], [dz]) would
	 * land on an interactable block within [USE_REACH] (an open fence gate, button, lever, ...) before any other solid
	 * block: the click would then interact with it instead of using the held item. Unknown cells count as not
	 * interactable. Allocation-free voxel walk of a few cells.
	 */
	fun interactableInUseReach(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, dx: Double, dy: Double, dz: Double): Boolean {
		var x = floor(eyeX).toInt()
		var y = floor(eyeY).toInt()
		var z = floor(eyeZ).toInt()
		val stepX = sign(dx).toInt()
		val stepY = sign(dy).toInt()
		val stepZ = sign(dz).toInt()
		val deltaX = if (dx != 0.0) abs(1.0 / dx) else Double.MAX_VALUE
		val deltaY = if (dy != 0.0) abs(1.0 / dy) else Double.MAX_VALUE
		val deltaZ = if (dz != 0.0) abs(1.0 / dz) else Double.MAX_VALUE
		var maxX = if (dx != 0.0) abs((x + max(stepX, 0) - eyeX) / dx) else Double.MAX_VALUE
		var maxY = if (dy != 0.0) abs((y + max(stepY, 0) - eyeY) / dy) else Double.MAX_VALUE
		var maxZ = if (dz != 0.0) abs((z + max(stepZ, 0) - eyeZ) / dz) else Double.MAX_VALUE
		var travelled = 0.0
		while (travelled <= USE_REACH) {
			val flags = cells.flags(x, y, z)
			if (flags and UNKNOWN == 0) {
				if (flags and NO_TARGET != 0) return true
				if (flags and ETHER_PASS == 0) return false
			}
			when {
				maxX <= maxY && maxX <= maxZ -> {
					travelled = maxX
					maxX += deltaX
					x += stepX
				}
				maxY <= maxZ -> {
					travelled = maxY
					maxY += deltaY
					y += stepY
				}
				else -> {
					travelled = maxZ
					maxZ += deltaZ
					z += stepZ
				}
			}
		}
		return false
	}

	/**
	 * The block an etherwarp onto [target] really has to hit: a thin cover on top of it that the body stands in but the ray
	 * stops on (one or two snow layers, a carpet) takes the warp, the player lands above it and drops onto the floor.
	 */
	fun coverOf(cells: WarpCells, target: Long): Long {
		val x = BlockPos.getX(target)
		val y = BlockPos.getY(target) + 1
		val z = BlockPos.getZ(target)
		return if (isCover(cells.flags(x, y, z))) BlockPos.asLong(x, y, z) else target
	}

	private fun isCover(flags: Int): Boolean =
		flags and (WarpBlocks.PASSABLE or CLEARANCE_BLOCK or ETHER_PASS or NO_TARGET or UNKNOWN or WarpBlocks.HARMFUL) ==
			(WarpBlocks.PASSABLE or CLEARANCE_BLOCK)

	/**
	 * How far the block under a landing at feet ([x], [y], [z]) lies from the click's ray (eye [eyeX], [eyeY], [eyeZ], look
	 * ([dx], [dy], [dz]), [range]): an etherwarp only ever lands on a block its ray touches, so a small distance tells the
	 * click's own landing on another block than planned from a foreign teleport.
	 */
	fun landingOffRay(
		eyeX: Double, eyeY: Double, eyeZ: Double, dx: Double, dy: Double, dz: Double, range: Double, x: Double, y: Double, z: Double,
	): Double {
		val bx = floor(x) + 0.5 - eyeX
		val by = floor(y + 0.01) - 0.5 - eyeY
		val bz = floor(z) + 0.5 - eyeZ
		val along = (bx * dx + by * dy + bz * dz).coerceIn(0.0, range)
		val ox = bx - dx * along
		val oy = by - dy * along
		val oz = bz - dz * along
		return sqrt(ox * ox + oy * oy + oz * oz)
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
		val out = FloatArray(2)
		return if (aimAtInto(cells, eyeX, eyeY, eyeZ, target, range, vary, out, DoubleArray(3))) out else null
	}

	/**
	 * [aimAt] writing yaw and pitch into [out]; [look] is scratch space for the look vectors. Allocates nothing for
	 * [vary] 0 (the planner's case). Returns false where [aimAt] returns null.
	 */
	fun aimAtInto(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double, vary: Long, out: FloatArray, look: DoubleArray,
	): Boolean {
		val tx = BlockPos.getX(target)
		val ty = BlockPos.getY(target)
		val tz = BlockPos.getZ(target)
		val cx = tx + 0.5 - eyeX
		val cy = ty + 0.5 - eyeY
		val cz = tz + 0.5 - eyeZ
		val centerDistance = sqrt(cx * cx + cy * cy + cz * cz)
		if (centerDistance > range + 1.5) return false
		val margin = aimMargin(centerDistance)
		if (vary != 0L) {
			val face = FACES.firstOrNull { facesEye(it, tx, ty, tz, eyeX, eyeY, eyeZ) }
			if (face != null) {
				val random = java.util.Random(vary)
				repeat(VARIED_AIM_POINTS) {
					// Triangular around the centre: mostly near it, rarely towards the edges of the inner half.
					val a = 0.5 + (random.nextDouble() + random.nextDouble() - 1.0) * VARIED_AIM_SPREAD
					val b = 0.5 + (random.nextDouble() + random.nextDouble() - 1.0) * VARIED_AIM_SPREAD
					val point = face.at(a, b)
					val dx = tx + point[0] - eyeX
					val dy = ty + point[1] - eyeY
					val dz = tz + point[2] - eyeZ
					val yaw = yawOf(dx, dz)
					val pitch = pitchOf(dx, dy, dz)
					if (hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, pitch, target, range, look) &&
						robust(cells, eyeX, eyeY, eyeZ, yaw, pitch, margin, target, range, look)
					) {
						out[0] = yaw
						out[1] = pitch
						return true
					}
				}
			}
		}
		var fallback = false
		var fallbackYaw = 0.0f
		var fallbackPitch = 0.0f
		for (faceIndex in FACES.indices) {
			val face = FACES[faceIndex]
			// Only faces turned towards the eye can be hit first.
			if (!facesEye(face, tx, ty, tz, eyeX, eyeY, eyeZ)) continue
			val points = face.pointArray
			for (pointIndex in points.indices) {
				val point = points[pointIndex]
				val dx = tx + point[0] - eyeX
				val dy = ty + point[1] - eyeY
				val dz = tz + point[2] - eyeZ
				val yaw = yawOf(dx, dz)
				val pitch = pitchOf(dx, dy, dz)
				if (!hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, pitch, target, range, look)) continue
				if (robust(cells, eyeX, eyeY, eyeZ, yaw, pitch, margin, target, range, look)) {
					out[0] = yaw
					out[1] = pitch
					return true
				}
				if (!fallback) {
					fallback = true
					fallbackYaw = yaw
					fallbackPitch = pitch
				}
			}
		}
		if (!fallback) return false
		out[0] = fallbackYaw
		out[1] = fallbackPitch
		return true
	}

	/**
	 * Thorough aim for a single deliberate warp (the etherwarp waypoint keybind; the bot keeps the cheaper [aimAt]):
	 * casts a [BEST_AIM_GRID]² grid of rays onto every face turned towards the eye, scores each hit by how far it sits
	 * from the nearest miss or face edge, seen from the eye (that clearance times the face's tilt over the distance, so
	 * a face seen edge-on scores low), and aims into the middle of the largest visible part of the block. [vary] picks a
	 * slightly different point among the near-best ones (same seed, same point). Returns yaw/pitch or null.
	 */
	fun bestAim(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double, vary: Long = 0L): FloatArray? {
		val point = bestAimPoint(cells, eyeX, eyeY, eyeZ, target, range, vary) ?: return null
		return rotationTo(eyeX, eyeY, eyeZ, point[0], point[1], point[2])
	}

	/** The world point [bestAim] looks at, so a moving eye can keep looking at the same spot. */
	fun bestAimPoint(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double, vary: Long = 0L): DoubleArray? {
		val tx = BlockPos.getX(target)
		val ty = BlockPos.getY(target)
		val tz = BlockPos.getZ(target)
		val cx = tx + 0.5 - eyeX
		val cy = ty + 0.5 - eyeY
		val cz = tz + 0.5 - eyeZ
		val centerDistance = sqrt(cx * cx + cy * cy + cz * cz)
		if (centerDistance > range + 1.5) return null
		val grid = BEST_AIM_GRID
		val cell = 1.0 / grid
		val hits = BooleanArray(grid * grid)
		val candidates = ArrayList<AimCandidate>()
		for (face in FACES) {
			if (!facesEye(face, tx, ty, tz, eyeX, eyeY, eyeZ)) continue
			val faceX = tx + 0.5 + face.nx * 0.5 - eyeX
			val faceY = ty + 0.5 + face.ny * 0.5 - eyeY
			val faceZ = tz + 0.5 + face.nz * 0.5 - eyeZ
			val faceDistance = sqrt(faceX * faceX + faceY * faceY + faceZ * faceZ).coerceAtLeast(0.5)
			// Cosine between the face normal and the direction to the eye: 1 head-on, near 0 edge-on.
			val tilt = -(faceX * face.nx + faceY * face.ny + faceZ * face.nz) / faceDistance
			if (tilt <= 0.0) continue
			var anyHit = false
			for (i in 0 until grid) for (j in 0 until grid) {
				val point = face.at((i + 0.5) * cell, (j + 0.5) * cell)
				val rotation = rotationTo(eyeX, eyeY, eyeZ, tx + point[0], ty + point[1], tz + point[2])
				val hit = hitsTarget(cells, eyeX, eyeY, eyeZ, rotation[0], rotation[1], target, range)
				hits[i * grid + j] = hit
				anyHit = anyHit || hit
			}
			if (!anyHit) continue
			for (i in 0 until grid) for (j in 0 until grid) {
				if (!hits[i * grid + j]) continue
				// Clearance in grid cells: to the face edge, and to the nearest missing ray (Chebyshev distance).
				var clearance = minOf(i, j, grid - 1 - i, grid - 1 - j) + 0.5
				for (mi in 0 until grid) for (mj in 0 until grid) {
					if (hits[mi * grid + mj]) continue
					val distance = max(abs(mi - i), abs(mj - j)) - 0.5
					if (distance < clearance) clearance = distance
				}
				candidates += AimCandidate(face, (i + 0.5) * cell, (j + 0.5) * cell, clearance * cell * tilt / faceDistance)
			}
		}
		if (candidates.isEmpty()) return null
		candidates.sortByDescending(AimCandidate::score)
		val best = candidates[0].score
		val margin = aimMargin(centerDistance)
		fun rotationOf(candidate: AimCandidate, a: Double, b: Double): DoubleArray? {
			val local = candidate.face.at(a, b)
			val point = doubleArrayOf(tx + local[0], ty + local[1], tz + local[2])
			val rotation = rotationTo(eyeX, eyeY, eyeZ, point[0], point[1], point[2])
			val good = hitsTarget(cells, eyeX, eyeY, eyeZ, rotation[0], rotation[1], target, range) &&
				robust(cells, eyeX, eyeY, eyeZ, rotation[0], rotation[1], margin, target, range)
			return point.takeIf { good }
		}
		if (vary != 0L) {
			// Like a player: somewhere in the middle of what is visible, not always the exact same spot.
			val pool = candidates.takeWhile { it.score >= best * BEST_AIM_POOL }
			val random = java.util.Random(vary)
			repeat(BEST_AIM_VARIED_TRIES) {
				val first = pool[random.nextInt(pool.size)]
				val second = pool[random.nextInt(pool.size)]
				val pick = if (second.score > first.score) second else first
				val a = (pick.a + (random.nextDouble() - 0.5) * cell).coerceIn(0.01, 0.99)
				val b = (pick.b + (random.nextDouble() - 0.5) * cell).coerceIn(0.01, 0.99)
				rotationOf(pick, a, b)?.let { return it }
			}
		}
		for (candidate in candidates.take(BEST_AIM_CHECKED)) rotationOf(candidate, candidate.a, candidate.b)?.let { return it }
		val first = candidates[0]
		val local = first.face.at(first.a, first.b)
		return doubleArrayOf(tx + local[0], ty + local[1], tz + local[2])
	}

	private class AimCandidate(val face: Face, val a: Double, val b: Double, val score: Double)

	private fun facesEye(face: Face, tx: Int, ty: Int, tz: Int, eyeX: Double, eyeY: Double, eyeZ: Double): Boolean {
		val faceCenterX = tx + 0.5 + face.nx * 0.5
		val faceCenterY = ty + 0.5 + face.ny * 0.5
		val faceCenterZ = tz + 0.5 + face.nz * 0.5
		return (eyeX - faceCenterX) * face.nx + (eyeY - faceCenterY) * face.ny + (eyeZ - faceCenterZ) * face.nz > 0.0
	}

	/**
	 * Whether the rotation's etherwarp from the eye hits [target] as robustly as [aimAt] prefers its aims: exactly, and
	 * with its neighbours a few centimetres off at the target still hitting it ([robust]). An exact hit alone may sit on
	 * a face's edge, where a rotation or position a little off on the server misses. [share] shrinks that margin.
	 */
	fun hitsRobustly(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, target: Long, range: Double, share: Float = 1.0f,
	): Boolean {
		val cx = BlockPos.getX(target) + 0.5 - eyeX
		val cy = BlockPos.getY(target) + 0.5 - eyeY
		val cz = BlockPos.getZ(target) + 0.5 - eyeZ
		val look = DoubleArray(3)
		return hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, pitch, target, range, look) &&
			robust(cells, eyeX, eyeY, eyeZ, yaw, pitch, aimMargin(sqrt(cx * cx + cy * cy + cz * cz)) * share, target, range, look)
	}

	/** [robust]'s margin in degrees for a target whose centre is [centerDistance] from the eye: [AIM_MARGIN_BLOCKS] there. */
	private fun aimMargin(centerDistance: Double): Float =
		Math.toDegrees(AIM_MARGIN_BLOCKS / centerDistance.coerceAtLeast(1.0)).toFloat().coerceIn(MIN_AIM_MARGIN_DEG, MAX_AIM_MARGIN_DEG)

	/** The rotation's neighbours [margin] degrees off in yaw and pitch still hit [target]. */
	private fun robust(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, margin: Float, target: Long, range: Double,
		look: DoubleArray = DoubleArray(3),
	): Boolean =
		hitsTarget(cells, eyeX, eyeY, eyeZ, yaw + margin, pitch, target, range, look) &&
			hitsTarget(cells, eyeX, eyeY, eyeZ, yaw - margin, pitch, target, range, look) &&
			hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, (pitch + margin).coerceAtMost(90.0f), target, range, look) &&
			hitsTarget(cells, eyeX, eyeY, eyeZ, yaw, (pitch - margin).coerceAtLeast(-90.0f), target, range, look)

	private fun hitsTarget(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, target: Long, range: Double,
		look: DoubleArray = DoubleArray(3),
	): Boolean {
		lookInto(yaw, pitch, look)
		return etherwarpTarget(cells, eyeX, eyeY, eyeZ, look[0], look[1], look[2], range) == target
	}

	/**
	 * Live client-level cells for re-validation on the client thread; unloaded chunks (and Bobby's cached ones, see
	 * [LoadedChunks]) read as unknown. Keeps the last chunk, so create one per use.
	 */
	fun levelCells(level: ClientLevel): WarpCells {
		val mutable = BlockPos.MutableBlockPos()
		var lastChunkX = Int.MIN_VALUE
		var lastChunkZ = Int.MIN_VALUE
		var lastChunk: LevelChunk? = null
		return WarpCells { x, y, z ->
			if (y < level.minY) {
				WarpBlocks.UNKNOWN_INFO
			} else if (y > level.maxY) {
				WarpBlocks.info(0)
			} else {
				val chunkX = x shr 4
				val chunkZ = z shr 4
				if (chunkX != lastChunkX || chunkZ != lastChunkZ) {
					lastChunkX = chunkX
					lastChunkZ = chunkZ
					lastChunk = LoadedChunks.get(level, chunkX, chunkZ)
				}
				val chunk = lastChunk
				if (chunk == null) WarpBlocks.UNKNOWN_INFO else WarpBlocks.info(chunk.getBlockState(mutable.set(x, y, z)))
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

		/** [points] as an array, for index loops without an iterator. */
		val pointArray: Array<DoubleArray> = points.toTypedArray()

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
	/**
	 * Vanilla's block interaction range (4.5) plus a margin: an interactable block closer than this can be under the
	 * crosshair, so a use click would interact with it instead of using the held item.
	 */
	const val USE_REACH = 4.6
	/** Sideways slack at the target that a chosen etherwarp aim must tolerate. */
	private const val AIM_MARGIN_BLOCKS = 0.04

	/** Varied aims: random points tried before the fixed grid, at most this far from the face centre per axis. */
	private const val VARIED_AIM_POINTS = 2
	private const val VARIED_AIM_SPREAD = 0.25
	private const val MIN_AIM_MARGIN_DEG = 0.02f
	private const val MAX_AIM_MARGIN_DEG = 0.5f
	/** [bestAim]: rays per face edge, the share of the best score still picked from, and how many points it verifies. */
	private const val BEST_AIM_GRID = 9
	private const val BEST_AIM_POOL = 0.7
	private const val BEST_AIM_VARIED_TRIES = 3
	private const val BEST_AIM_CHECKED = 12
}
