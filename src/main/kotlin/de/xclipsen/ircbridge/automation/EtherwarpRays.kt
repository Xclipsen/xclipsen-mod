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
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sin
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
	 * Look vector as Hypixel casts a click: the server stores the rotation as `wrapDegrees(yaw) % 360` and
	 * `clamp(wrapDegrees(pitch), -90, 90) % 360` and takes exact double sines. Mth's 65536-entry table, up to 0.006 blocks
	 * off at 60 blocks, contradicts three of the 1,562 etherwarps measured on 2026-12-19, exact sines none
	 * (docs/hideonleaf-planner.md, "Lines along an edge"). The testmod's server casts with this function too.
	 */
	fun look(yaw: Float, pitch: Float): DoubleArray {
		val out = DoubleArray(3)
		lookInto(yaw, pitch, out)
		return out
	}

	/** [look] written into [out] (x, y, z), for hot loops that must not allocate. */
	fun lookInto(yaw: Float, pitch: Float, out: DoubleArray) {
		val serverYaw = Math.toRadians((Mth.wrapDegrees(yaw) % 360.0f).toDouble())
		val serverPitch = Math.toRadians((Mth.clamp(Mth.wrapDegrees(pitch), -90.0f, 90.0f) % 360.0f).toDouble())
		val pitchCos = cos(serverPitch)
		out[0] = -sin(serverYaw) * pitchCos
		out[1] = -sin(serverPitch)
		out[2] = cos(serverYaw) * pitchCos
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
	 * [result] once with a RAY_* status and the deciding cell, and before that [crossing] with each cell the ray leaves,
	 * the axis it leaves it along (0 x, 1 y, 2 z) and where on the ray it meets the cell's next plane of each axis (shares
	 * of [range]).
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
		crossing: (x: Int, y: Int, z: Int, axis: Int, toX: Double, toY: Double, toZ: Double) -> Unit = { _, _, _, _, _, _, _ -> },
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
					crossing(x, y, z, 0, maxX, maxY, maxZ)
					maxX += deltaX
					x += stepX
				}
				maxY <= maxZ -> {
					crossing(x, y, z, 1, maxX, maxY, maxZ)
					maxY += deltaY
					y += stepY
				}
				else -> {
					crossing(x, y, z, 2, maxX, maxY, maxZ)
					maxZ += deltaZ
					z += stepZ
				}
			}
		}
		return result(RAY_GAVE_UP, x, y, z)
	}

	/**
	 * How far (blocks at the target, at most [CLEARANCE_CAP]) the etherwarp ray along the unit direction ([dx], [dy], [dz]) may
	 * turn before a block edge sends it elsewhere: the edge of a block it passes (or of an open gate, button or lever within
	 * [USE_REACH], which takes the click), or [target]'s own outline. Never more than the [range] left behind the point it
	 * enters the target at. Below [MIN_CLEARANCE] it is the ray's distance from an edge it all but touches; [NO_HIT] when it
	 * does not hit [target] at all.
	 *
	 * A ray that touches an edge goes on into any of the cells around that edge, on the server into another one than here.
	 * That is no rare case: from the middle of one block to the middle of another the slope is a plain fraction, and at 45
	 * degrees every step goes exactly over a corner.
	 */
	fun clearance(cells: WarpCells, x0: Double, y0: Double, z0: Double, dx: Double, dy: Double, dz: Double, range: Double, target: Long): Double {
		// An axis the ray does not move along still has planes beside it: it moves a hair instead.
		val ux = moving(dx)
		val uy = moving(dy)
		val uz = moving(dz)
		val lx = abs(ux)
		val ly = abs(uy)
		val lz = abs(uz)
		val stepX = sign(ux).toInt()
		val stepY = sign(uy).toInt()
		val stepZ = sign(uz).toInt()
		// Way along the ray between two planes -> distance from the edge they form.
		val xy = lx * ly / sqrt(lx * lx + ly * ly)
		val yz = ly * lz / sqrt(ly * ly + lz * lz)
		val xz = lx * lz / sqrt(lx * lx + lz * lz)
		val tx = BlockPos.getX(target) + 0.5 - x0
		val ty = BlockPos.getY(target) + 0.5 - y0
		val tz = BlockPos.getZ(target) + 0.5 - z0
		val distance = sqrt(tx * tx + ty * ty + tz * tz)
		var room = CLEARANCE_CAP
		return traceEtherwarp(
			cells, x0, y0, z0, ux, uy, uz, range,
			crossing = { x, y, z, axis, toX, toY, toZ ->
				val at = when (axis) {
					0 -> toX
					1 -> toY
					else -> toZ
				}
				val scale = distance / (at * range).coerceAtLeast(STILL_AXIS)
				// For both other axes: how far beside the edge ahead (the ray would leave the cell the other way first) and
				// the one behind it passes.
				if (axis != 0) {
					val edge = if (axis == 1) xy else xz
					val past = (toX - at) * range * edge
					val ahead = roomBeside(past, scale)
					if (ahead < room && stops(cells, x0, y0, z0, x + stepX, y, z)) room = ahead
					val behind = roomBeside(edge / lx - past, scale)
					if (behind < room && stops(cells, x0, y0, z0, x - stepX, if (axis == 1) y + stepY else y, if (axis == 1) z else z + stepZ)) room = behind
				}
				if (axis != 1) {
					val edge = if (axis == 0) xy else yz
					val past = (toY - at) * range * edge
					val ahead = roomBeside(past, scale)
					if (ahead < room && stops(cells, x0, y0, z0, x, y + stepY, z)) room = ahead
					val behind = roomBeside(edge / ly - past, scale)
					if (behind < room && stops(cells, x0, y0, z0, if (axis == 0) x + stepX else x, y - stepY, if (axis == 0) z else z + stepZ)) room = behind
				}
				if (axis != 2) {
					val edge = if (axis == 0) xz else yz
					val past = (toZ - at) * range * edge
					val ahead = roomBeside(past, scale)
					if (ahead < room && stops(cells, x0, y0, z0, x, y, z + stepZ)) room = ahead
					val behind = roomBeside(edge / lz - past, scale)
					if (behind < room && stops(cells, x0, y0, z0, if (axis == 0) x + stepX else x, if (axis == 0) y else y + stepY, z - stepZ)) room = behind
				}
			},
		) { status, x, y, z ->
			if (status != RAY_TARGET || BlockPos.asLong(x, y, z) != target) return NO_HIT
			// The target's own outline: where the ray meets the near and the far plane of each axis.
			val nearX = (tx - 0.5 * stepX) / ux
			val nearY = (ty - 0.5 * stepY) / uy
			val nearZ = (tz - 0.5 * stepZ) / uz
			val farX = nearX + 1.0 / lx
			val farY = nearY + 1.0 / ly
			val farZ = nearZ + 1.0 / lz
			val outline = minOf(minOf(farY - nearX, farX - nearY) * xy, minOf(farZ - nearY, farY - nearZ) * yz, minOf(farZ - nearX, farX - nearZ) * xz)
			val left = range - maxOf(nearX, nearY, nearZ)
			max(0.0, minOf(room, outline, left))
		}
	}

	/** [clearance] of an edge the ray passes [past] blocks away, [scale] times nearer to the eye than the target. */
	private fun roomBeside(past: Double, scale: Double): Double = if (past < MIN_CLEARANCE) past else max(MIN_CLEARANCE, past * scale)

	private fun moving(direction: Double): Double = if (abs(direction) < STILL_AXIS) STILL_AXIS else direction

	/** Cell ([x], [y], [z]) ends an etherwarp ray from the eye, as in [traceEtherwarp]. */
	private fun stops(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, x: Int, y: Int, z: Int): Boolean {
		val flags = cells.flags(x, y, z)
		return flags and ETHER_PASS == 0 || flags and NO_TARGET != 0 && withinUseReach(eyeX, eyeY, eyeZ, x, y, z)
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
	 * towards the eye (top face first): the first one that runs [GOOD_CLEARANCE] beside every edge on its way
	 * ([clearance]), otherwise the one with the most room. A line closer than [MIN_CLEARANCE] to an edge counts as blocked:
	 * when only such points are found, a finer grid of the same faces is tried, and then there is no aim (the callers go on
	 * to another target, launch point or stand). A non-zero [vary] seed first tries a few points scattered around the
	 * centre of the first face turned towards the eye (the same seed gives the same point), so hand-made aims are not
	 * always dead centre. [touching] is for a click that must go now (a fall, an open shell): it looks closer, and with no
	 * clear line anywhere it takes one along an edge, since a coin toss is better than none there. Returns yaw/pitch or null.
	 */
	fun aimAt(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double, vary: Long = 0L, touching: Boolean = false,
	): FloatArray? {
		val out = FloatArray(2)
		return if (aimAtInto(cells, eyeX, eyeY, eyeZ, target, range, vary, out, DoubleArray(3), touching)) out else null
	}

	/**
	 * [aimAt] writing yaw and pitch into [out]; [look] is scratch space for the look vectors. Allocates nothing for
	 * [vary] 0 (the planner's case). Returns false where [aimAt] returns null.
	 */
	fun aimAtInto(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double, vary: Long, out: FloatArray, look: DoubleArray,
		touching: Boolean = false,
	): Boolean {
		val tx = BlockPos.getX(target)
		val ty = BlockPos.getY(target)
		val tz = BlockPos.getZ(target)
		val cx = tx + 0.5 - eyeX
		val cy = ty + 0.5 - eyeY
		val cz = tz + 0.5 - eyeZ
		if (sqrt(cx * cx + cy * cy + cz * cz) > range + 1.5) return false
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
					if (clearanceAt(cells, eyeX, eyeY, eyeZ, yaw, pitch, range, target, look) >= GOOD_CLEARANCE) {
						out[0] = yaw
						out[1] = pitch
						return true
					}
				}
			}
		}
		val coarse = bestPoint(cells, eyeX, eyeY, eyeZ, target, range, out, look) { it.pointArray }
		if (coarse >= MIN_CLEARANCE) return true
		if (touching) return bestPoint(cells, eyeX, eyeY, eyeZ, target, range, out, look) { it.anyPoints } >= 0.0
		return coarse >= 0.0 && bestPoint(cells, eyeX, eyeY, eyeZ, target, range, out, look) { it.finePoints } >= MIN_CLEARANCE
	}

	/**
	 * The rotation into [out] of the first of the aim points [pointsOf] gives for [target]'s faces turned towards the eye
	 * with [GOOD_CLEARANCE], else of the one with the most; returns its [clearance], [NO_HIT] when none hits.
	 */
	private inline fun bestPoint(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long, range: Double, out: FloatArray, look: DoubleArray,
		pointsOf: (Face) -> Array<DoubleArray>,
	): Double {
		val tx = BlockPos.getX(target)
		val ty = BlockPos.getY(target)
		val tz = BlockPos.getZ(target)
		var best = NO_HIT
		for (faceIndex in FACES.indices) {
			val face = FACES[faceIndex]
			// Only faces turned towards the eye can be hit first.
			if (!facesEye(face, tx, ty, tz, eyeX, eyeY, eyeZ)) continue
			val points = pointsOf(face)
			for (pointIndex in points.indices) {
				val point = points[pointIndex]
				val dx = tx + point[0] - eyeX
				val dy = ty + point[1] - eyeY
				val dz = tz + point[2] - eyeZ
				// Most points of a hidden block miss: the angles are only worked out for the ones that hit.
				if (!sees(cells, eyeX, eyeY, eyeZ, dx, dy, dz, target, range)) continue
				val yaw = yawOf(dx, dz)
				val pitch = pitchOf(dx, dy, dz)
				val clear = clearanceAt(cells, eyeX, eyeY, eyeZ, yaw, pitch, range, target, look)
				if (clear <= best) continue
				best = clear
				out[0] = yaw
				out[1] = pitch
				if (clear >= GOOD_CLEARANCE) return clear
			}
		}
		return best
	}

	/**
	 * Thorough aim for a single deliberate warp (the etherwarp waypoint keybind; the bot keeps the cheaper [aimAt]):
	 * casts a [BEST_AIM_GRID]² grid of rays onto every face turned towards the eye, scores each hit by how far it sits
	 * from the nearest miss or face edge, seen from the eye (that clearance times the face's tilt over the distance, so
	 * a face seen edge-on scores low), and aims into the middle of the largest visible part of the block. [vary] picks a
	 * slightly different point among the near-best ones (same seed, same point). When none of the best has
	 * [GOOD_CLEARANCE], the hit with the most room is taken. Returns yaw/pitch or null, also when every hit runs along an edge.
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
				val hit = sees(cells, eyeX, eyeY, eyeZ, tx + point[0] - eyeX, ty + point[1] - eyeY, tz + point[2] - eyeZ, target, range)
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
		fun rotationOf(candidate: AimCandidate, a: Double, b: Double): DoubleArray? {
			val local = candidate.face.at(a, b)
			val point = doubleArrayOf(tx + local[0], ty + local[1], tz + local[2])
			val rotation = rotationTo(eyeX, eyeY, eyeZ, point[0], point[1], point[2])
			return point.takeIf { hitsRobustly(cells, eyeX, eyeY, eyeZ, rotation[0], rotation[1], target, range) }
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
		var widest: DoubleArray? = null
		var most = MIN_CLEARANCE
		val look = DoubleArray(3)
		for (candidate in candidates) {
			val local = candidate.face.at(candidate.a, candidate.b)
			val dx = tx + local[0] - eyeX
			val dy = ty + local[1] - eyeY
			val dz = tz + local[2] - eyeZ
			val room = clearanceAt(cells, eyeX, eyeY, eyeZ, yawOf(dx, dz), pitchOf(dx, dy, dz), range, target, look)
			if (room < most) continue
			most = room
			widest = doubleArrayOf(tx + local[0], ty + local[1], tz + local[2])
		}
		return widest
	}

	private class AimCandidate(val face: Face, val a: Double, val b: Double, val score: Double)

	private fun facesEye(face: Face, tx: Int, ty: Int, tz: Int, eyeX: Double, eyeY: Double, eyeZ: Double): Boolean {
		val faceCenterX = tx + 0.5 + face.nx * 0.5
		val faceCenterY = ty + 0.5 + face.ny * 0.5
		val faceCenterZ = tz + 0.5 + face.nz * 0.5
		return (eyeX - faceCenterX) * face.nx + (eyeY - faceCenterY) * face.ny + (eyeZ - faceCenterZ) * face.nz > 0.0
	}

	/**
	 * Whether the rotation's etherwarp from the eye hits [target] with [share] of the room beside every edge that [aimAt]
	 * wants for its aims ([GOOD_CLEARANCE]).
	 */
	fun hitsRobustly(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, target: Long, range: Double, share: Double = 1.0,
	): Boolean = clearanceAt(cells, eyeX, eyeY, eyeZ, yaw, pitch, range, target) >= GOOD_CLEARANCE * share

	/**
	 * No ray from the eye hits [target] robustly ([hitsRobustly]) for sure: the blocks before it leave only its top, and that
	 * lies too flat to the ray. Costs two cells, where looking for an aim takes up to 36 rays per block of a long level floor.
	 */
	fun grazes(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, target: Long): Boolean {
		val x = BlockPos.getX(target)
		val y = BlockPos.getY(target)
		val z = BlockPos.getZ(target)
		val dx = x + 0.5 - eyeX
		val dz = z + 0.5 - eyeZ
		val over = eyeY - (y + 1.0)
		val away = max(abs(dx), abs(dz)) - 0.5
		if (over <= 0.0 || away < USE_REACH) return false
		// The ray passes over the top between its near and its far edge: at most half its height over the block before is room.
		val nearest = sqrt(away * away + over * over)
		if (0.5 * over / away * (nearest + 1.5) / nearest >= GOOD_CLEARANCE) return false
		return covers(cells, x - sign(dx).toInt(), y, z, abs(dx)) && covers(cells, x, y, z - sign(dz).toInt(), abs(dz))
	}

	/** Cell ([x], [y], [z]) before a block [away] blocks from the eye along that axis hides that side of it; within half a block the eye does not see the side at all. */
	private fun covers(cells: WarpCells, x: Int, y: Int, z: Int, away: Double): Boolean = away <= 0.5 || cells.flags(x, y, z) and ETHER_PASS == 0

	/**
	 * Whether a click from the eye with this rotation goes to [target] for sure: it hits, and not along an edge
	 * ([MIN_CLEARANCE]). The last check before an etherwarp click.
	 */
	fun hitsClearly(cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, target: Long, range: Double): Boolean =
		clearanceAt(cells, eyeX, eyeY, eyeZ, yaw, pitch, range, target) >= MIN_CLEARANCE

	/**
	 * The block an etherwarp click from the eye with this rotation goes to, or [NONE]: none is hit, or the ray runs along
	 * an edge ([MIN_CLEARANCE]), which only counts with [touching].
	 */
	fun clickTarget(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, range: Double, touching: Boolean = false,
	): Long {
		val look = look(yaw, pitch)
		val target = etherwarpTarget(cells, eyeX, eyeY, eyeZ, look[0], look[1], look[2], range)
		if (target == NONE || touching) return target
		return if (clearance(cells, eyeX, eyeY, eyeZ, look[0], look[1], look[2], range, target) >= MIN_CLEARANCE) target else NONE
	}

	/** The etherwarp ray from the eye along ([dx], [dy], [dz]) (any length) hits [target]. */
	fun sees(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, dx: Double, dy: Double, dz: Double, target: Long, range: Double,
	): Boolean {
		val length = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(STILL_AXIS)
		return etherwarpTarget(cells, eyeX, eyeY, eyeZ, dx / length, dy / length, dz / length, range) == target
	}

	/** [clearance] of a click with this rotation. */
	fun clearanceAt(
		cells: WarpCells, eyeX: Double, eyeY: Double, eyeZ: Double, yaw: Float, pitch: Float, range: Double, target: Long,
		look: DoubleArray = DoubleArray(3),
	): Double {
		lookInto(yaw, pitch, look)
		return clearance(cells, eyeX, eyeY, eyeZ, look[0], look[1], look[2], range, target)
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

		/**
		 * Two points either side of the centre and four around it; an array, for index loops without an iterator. Never the
		 * centre itself: from the middle of a block it lies in line with block edges.
		 */
		val pointArray: Array<DoubleArray> =
			arrayOf(beside(OFF_CENTRE), beside(-OFF_CENTRE), at(LOW, LOW), at(LOW, HIGH), at(HIGH, LOW), at(HIGH, HIGH))

		/** The point [way] blocks sideways of the centre. */
		private fun beside(way: Double): DoubleArray = if (axis == 0) at(0.5, 0.5 + way) else at(0.5 + way, 0.5)

		/** A grid over the whole face, none of its points on a line through block middles ([aimAt]'s second look). */
		val finePoints: Array<DoubleArray> = Array(FINE_GRID * FINE_GRID) { at((it / FINE_GRID + 0.5) / FINE_GRID + FINE_SHIFT, (it % FINE_GRID + 0.5) / FINE_GRID - FINE_SHIFT) }

		/** All of these and two a hair beside the centre, on either side of an edge a centre line touches ([aimAt]'s last look). */
		val anyPoints: Array<DoubleArray> = arrayOf(*pointArray, *finePoints, beside(HAIR), beside(-HAIR))

		private companion object {
			const val LOW = 0.2
			const val HIGH = 0.8
			const val OFF_CENTRE = 0.03
			const val HAIR = 0.001
			const val FINE_GRID = 6
			const val FINE_SHIFT = 0.013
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
	/** [clearance] of a ray that does not hit its target. */
	const val NO_HIT = -1.0
	/** [clearance] looks no further than this beside the ray. */
	private const val CLEARANCE_CAP = 0.25
	/**
	 * Room (blocks) beside every edge an aim is taken with at once. The camera of a running warp and a landing a little
	 * off its middle still hit with it.
	 */
	const val GOOD_CLEARANCE = 0.04
	/**
	 * A line this close to an edge counts as blocked. Measured on Hypixel (docs/hideonleaf-planner.md, "Lines along an
	 * edge"): 6 of the 10 clicks that touched an edge missed, of the 1,488 that passed every edge by 0.00016 blocks or more
	 * none because of an edge. Ten times that, for a yaw turned around many times (float steps) and off-centre feet.
	 */
	const val MIN_CLEARANCE = 0.002
	private const val STILL_AXIS = 1.0E-9

	/** Varied aims: random points tried before the fixed grid, at most this far from the face centre per axis. */
	private const val VARIED_AIM_POINTS = 2
	private const val VARIED_AIM_SPREAD = 0.25
	/** [bestAim]: rays per face edge, the share of the best score still picked from, and how many points it verifies. */
	private const val BEST_AIM_GRID = 9
	private const val BEST_AIM_POOL = 0.7
	private const val BEST_AIM_VARIED_TRIES = 3
	private const val BEST_AIM_CHECKED = 12
}
