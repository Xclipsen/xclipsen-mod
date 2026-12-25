package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.TransmissionFlags.BOTTOM_SLAB
import de.xclipsen.ircbridge.automation.TransmissionFlags.EXACT
import de.xclipsen.ircbridge.automation.TransmissionFlags.FULL_CUBE
import de.xclipsen.ircbridge.automation.TransmissionFlags.LANDING_SHAPE
import de.xclipsen.ircbridge.automation.TransmissionFlags.PANE
import de.xclipsen.ircbridge.automation.TransmissionFlags.PASSABLE
import net.minecraft.core.BlockPos
import kotlin.math.floor

/**
 * Instant transmission (AOTV right click) landing prediction, matching the testmod's `AotvSimulation.TransmissionPredictor`
 * (itself after shizo's AotvUtils.predictTeleport): a 0.01-step obstacle march along the eye ray cuts the range at
 * partial shapes, then whole-block steps 1..k are centred on their cell (feet at the floor of the step point), each
 * needs a landing ray from the eye to the cell centre, may drop one block onto the floor below, needs a free 0.6×1.8
 * body, and the march stops at the first obstruction. Shortened teleports are normal. Any unknown cell aborts (null)
 * instead of guessing.
 *
 * The close-floor rule (a step just above a full-cube floor stops the march from going lower afterwards) does not
 * always hold on Hypixel: a steep look down along a ledge edge was predicted on the ledge but landed one step further,
 * beside it in the air (twice, at the same aim). [predict] with `closeFloor = false` gives that other outcome, so the
 * escape checks can require both to be safe.
 */
internal object Transmission {
	fun predict(
		cells: WarpCells,
		startX: Double,
		startY: Double,
		startZ: Double,
		eyeHeight: Double,
		dx: Double,
		dy: Double,
		dz: Double,
		distance: Double,
		closeFloor: Boolean = true,
	): DoubleArray? {
		val out = DoubleArray(3)
		return if (predictInto(cells, startX, startY, startZ, eyeHeight, dx, dy, dz, distance, out, closeFloor)) out else null
	}

	/** [predict] writing the landing feet position into [out]; false where [predict] returns null. Allocates nothing. */
	fun predictInto(
		cells: WarpCells,
		startX: Double,
		startY: Double,
		startZ: Double,
		eyeHeight: Double,
		dx: Double,
		dy: Double,
		dz: Double,
		distance: Double,
		out: DoubleArray,
		closeFloor: Boolean = true,
	): Boolean {
		val startCell = cells.info(floor(startX).toInt(), floor(startY).toInt(), floor(startZ).toInt())
		if (startCell.flags and WarpBlocks.UNKNOWN != 0) return false
		// An open fence gate, button or lever under the crosshair would take the click: no transmission from this look.
		if (EtherwarpRays.interactableInUseReach(cells, startX, startY + eyeHeight, startZ, dx, dy, dz)) return false

		val eyeX = startX
		val eyeY = startY + eyeHeight
		val eyeZ = startZ
		val range = floor(distance).toInt()
		var k = range
		var cellX = Int.MIN_VALUE
		var cellY = Int.MIN_VALUE
		var cellZ = Int.MIN_VALUE
		var block = startCell
		val samples = range * 100
		var i = 0
		while (i <= samples) {
			val t = i / 100.0
			val px = eyeX + dx * t
			val py = eyeY + dy * t
			val pz = eyeZ + dz * t
			val bx = floor(px).toInt()
			val by = floor(py).toInt()
			val bz = floor(pz).toInt()
			if (bx != cellX || by != cellY || bz != cellZ) {
				cellX = bx
				cellY = by
				cellZ = bz
				block = cells.info(bx, by, bz)
				if (block.flags and WarpBlocks.UNKNOWN != 0) return false
			}
			if (block.aotv and PASSABLE != 0 || block.aotv and FULL_CUBE != 0) {
				// Nothing in this cell can stop the march: jump to the last 0.01 sample still inside it. A cell is
				// convex, so when that sample is inside, every sample in between is too; the result is identical.
				i = lastSampleInCell(eyeX, eyeY, eyeZ, dx, dy, dz, i, samples, bx, by, bz) + 1
				continue
			}
			val passesOutside = block.aotv and (BOTTOM_SLAB or PANE or EXACT) != 0
			if (!passesOutside || boxesContain(block.boxes, bx, by, bz, px, py, pz)) {
				k = floor(t).toInt()
				break
			}
			i++
		}

		var landed = false
		var landingX = 0.0
		var landingY = 0.0
		var landingZ = 0.0
		var closeFloorY = Double.NaN
		for (step in 1..k) {
			val px = eyeX + dx * step
			val py = eyeY + dy * step
			val pz = eyeZ + dz * step
			val x = floor(px) + 0.5
			var y = floor(py)
			val z = floor(pz) + 0.5
			val tx = floor(x).toInt()
			val ty = y.toInt()
			val tz = floor(z).toInt()
			when (landingRay(cells, eyeX, eyeY, eyeZ, tx, ty, tz)) {
				UNKNOWN_RESULT -> return false
				BLOCKED -> break
			}
			if (closeFloor && !closeFloorY.isNaN() && y < closeFloorY) break
			val below = cells.info(tx, ty - 1, tz)
			if (below.flags and WarpBlocks.UNKNOWN != 0) return false
			if (below.aotv and PASSABLE == 0 && below.aotv and FULL_CUBE != 0 && py - y < 0.31) {
				val free = body(cells, x, y, z)
				if (free == UNKNOWN_RESULT) return false
				if (free == FREE) closeFloorY = y
			}
			if (below.aotv and PASSABLE != 0) {
				val lowerFree = body(cells, x, y - 1.0, z)
				if (lowerFree == UNKNOWN_RESULT) return false
				if (lowerFree == FREE) {
					when (landingRay(cells, eyeX, eyeY, eyeZ, tx, ty - 1, tz)) {
						UNKNOWN_RESULT -> return false
						FREE -> y -= 1.0
					}
				}
			}
			when (body(cells, x, y, z)) {
				UNKNOWN_RESULT -> return false
				BLOCKED -> break
			}
			landed = true
			landingX = x
			landingY = y
			landingZ = z
		}
		if (!landed) return false
		out[0] = landingX
		out[1] = landingY
		out[2] = landingZ
		return true
	}

	/**
	 * Whether a transmission from the feet ([feetX], [feetY], [feetZ], standing eye) at [yaw]/[pitch] lands in cell
	 * [landing] under both close-floor outcomes ([predict]), so either way Hypixel takes the feet end up there.
	 */
	fun landsOn(cells: WarpCells, feetX: Double, feetY: Double, feetZ: Double, yaw: Float, pitch: Float, range: Double, landing: Long): Boolean {
		val direction = EtherwarpRays.look(yaw, pitch)
		val out = DoubleArray(3)
		for (closeFloor in CLOSE_FLOOR_OUTCOMES) {
			if (!predictInto(
					cells, feetX, feetY, feetZ, EtherwarpRays.STAND_EYE_HEIGHT, direction[0], direction[1], direction[2], range, out, closeFloor,
				)
			) {
				return false
			}
			if (floor(out[0]).toInt() != BlockPos.getX(landing) || floor(out[1] + LANDING_Y_EPSILON).toInt() != BlockPos.getY(landing) ||
				floor(out[2]).toInt() != BlockPos.getZ(landing)
			) {
				return false
			}
		}
		return true
	}

	/**
	 * The feet cell a transmission from the standing eye at the feet lands in under both close-floor outcomes, or
	 * [EtherwarpRays.NONE] when they differ or it does not go ([landsOn] for a cell not known beforehand).
	 */
	fun landingCell(cells: WarpCells, feetX: Double, feetY: Double, feetZ: Double, yaw: Float, pitch: Float, range: Double): Long {
		val direction = EtherwarpRays.look(yaw, pitch)
		val out = DoubleArray(3)
		if (!predictInto(cells, feetX, feetY, feetZ, EtherwarpRays.STAND_EYE_HEIGHT, direction[0], direction[1], direction[2], range, out)) return EtherwarpRays.NONE
		val landing = BlockPos.asLong(floor(out[0]).toInt(), floor(out[1] + LANDING_Y_EPSILON).toInt(), floor(out[2]).toInt())
		return if (landsOn(cells, feetX, feetY, feetZ, yaw, pitch, range, landing)) landing else EtherwarpRays.NONE
	}

	/**
	 * A rotation from the feet's standing eye towards [aimX], [aimY], [aimZ] (or a little above or below it) whose
	 * transmission lands in cell [landing] ([landsOn]), written into [out] as yaw and pitch; false when none does.
	 */
	fun aimOnto(
		cells: WarpCells,
		feetX: Double,
		feetY: Double,
		feetZ: Double,
		aimX: Double,
		aimY: Double,
		aimZ: Double,
		range: Double,
		landing: Long,
		out: FloatArray,
	): Boolean {
		val eyeY = feetY + EtherwarpRays.STAND_EYE_HEIGHT
		for (offset in AIM_OFFSETS) {
			val rotation = EtherwarpRays.rotationTo(feetX, eyeY, feetZ, aimX, aimY + offset, aimZ)
			if (!landsOn(cells, feetX, feetY, feetZ, rotation[0], rotation[1], range, landing)) continue
			out[0] = rotation[0]
			out[1] = rotation[1]
			return true
		}
		return false
	}

	/**
	 * Index of the last march sample (t = index / 100) in cell (cellX, cellY, cellZ), starting from sample [from] which
	 * is in it; falls back to [from] when the estimate lands outside the cell (rounding at a face).
	 */
	private fun lastSampleInCell(
		eyeX: Double,
		eyeY: Double,
		eyeZ: Double,
		dx: Double,
		dy: Double,
		dz: Double,
		from: Int,
		samples: Int,
		cellX: Int,
		cellY: Int,
		cellZ: Int,
	): Int {
		val t = from / 100.0
		val exit = minOf(
			axisExit(eyeX + dx * t, dx, cellX),
			axisExit(eyeY + dy * t, dy, cellY),
			axisExit(eyeZ + dz * t, dz, cellZ),
		)
		if (exit.isInfinite()) return samples
		val candidate = minOf(samples, floor((t + exit) * 100.0).toInt() - 1)
		if (candidate <= from) return from
		val ct = candidate / 100.0
		val inside = floor(eyeX + dx * ct).toInt() == cellX && floor(eyeY + dy * ct).toInt() == cellY && floor(eyeZ + dz * ct).toInt() == cellZ
		return if (inside) candidate else from
	}

	/** Ray distance from [position] to the face of cell [cell] it leaves through along one axis. */
	private fun axisExit(position: Double, direction: Double, cell: Int): Double = when {
		direction > 0.0 -> (cell + 1 - position) / direction
		direction < 0.0 -> (cell - position) / direction
		else -> Double.POSITIVE_INFINITY
	}

	/** Like `AABB.contains` on each box moved to the cell (half-open on the max side). */
	private fun boxesContain(boxes: DoubleArray, cellX: Int, cellY: Int, cellZ: Int, x: Double, y: Double, z: Double): Boolean {
		var index = 0
		while (index + 5 < boxes.size) {
			if (x >= boxes[index] + cellX && x < boxes[index + 3] + cellX && y >= boxes[index + 1] + cellY && y < boxes[index + 4] + cellY &&
				z >= boxes[index + 2] + cellZ && z < boxes[index + 5] + cellZ
			) {
				return true
			}
			index += 6
		}
		return false
	}

	/** Whether the 0.6×1.8 body at feet (x, y, z) is free of collision boxes; unknown cells count as blocked. */
	fun noCollision(cells: WarpCells, x: Double, y: Double, z: Double): Boolean = body(cells, x, y, z) == FREE

	/**
	 * Body test like `noBlockCollision(player, AABB(x-0.3, y, z-0.3, x+0.3, y+1.8, z+0.3))`: strict overlap with the
	 * collision boxes of every cell the box touches, plus the cell below for shapes taller than a block (fences, walls).
	 */
	private fun body(cells: WarpCells, x: Double, y: Double, z: Double): Int {
		val minX = x - 0.3
		val minY = y
		val minZ = z - 0.3
		val maxX = x + 0.3
		val maxY = y + 1.8
		val maxZ = z + 0.3
		for (cx in floor(minX).toInt()..floor(maxX - EPSILON).toInt()) {
			for (cy in floor(minY).toInt() - 1..floor(maxY - EPSILON).toInt()) {
				for (cz in floor(minZ).toInt()..floor(maxZ - EPSILON).toInt()) {
					val info = cells.info(cx, cy, cz)
					if (info.flags and WarpBlocks.UNKNOWN != 0) return UNKNOWN_RESULT
					val boxes = info.boxes
					var index = 0
					while (index + 5 < boxes.size) {
						if (minX < cx + boxes[index + 3] - EPSILON && maxX > cx + boxes[index] + EPSILON &&
							minY < cy + boxes[index + 4] - EPSILON && maxY > cy + boxes[index + 1] + EPSILON &&
							minZ < cz + boxes[index + 5] - EPSILON && maxZ > cz + boxes[index + 2] + EPSILON
						) {
							return BLOCKED
						}
						index += 6
					}
				}
			}
		}
		return FREE
	}

	/**
	 * `BlockGetter.traverseBlocks` from the eye to the centre of the target cell, as in the sim: passable cells are
	 * skipped, full cubes block, landing shapes (chests, slabs, stairs, end portal frames) block when the eye is inside
	 * one of their boxes or `AABB.clip` finds the segment crossing a face. Unknown cells return [UNKNOWN_RESULT].
	 */
	private fun landingRay(cells: WarpCells, startX: Double, startY: Double, startZ: Double, targetX: Int, targetY: Int, targetZ: Int): Int {
		val endX = targetX + 0.5
		val endY = targetY + 0.5
		val endZ = targetZ + 0.5
		if (startX == endX && startY == endY && startZ == endZ) return FREE
		val toX = lerp(-1.0E-7, endX, startX)
		val toY = lerp(-1.0E-7, endY, startY)
		val toZ = lerp(-1.0E-7, endZ, startZ)
		val fromX = lerp(-1.0E-7, startX, endX)
		val fromY = lerp(-1.0E-7, startY, endY)
		val fromZ = lerp(-1.0E-7, startZ, endZ)
		var x = floor(fromX).toInt()
		var y = floor(fromY).toInt()
		var z = floor(fromZ).toInt()
		var result = landingCell(cells, x, y, z, startX, startY, startZ, endX, endY, endZ)
		if (result != FREE) return result
		val rayX = toX - fromX
		val rayY = toY - fromY
		val rayZ = toZ - fromZ
		val sx = sign(rayX)
		val sy = sign(rayY)
		val sz = sign(rayZ)
		val deltaX = if (sx == 0) Double.MAX_VALUE else sx / rayX
		val deltaY = if (sy == 0) Double.MAX_VALUE else sy / rayY
		val deltaZ = if (sz == 0) Double.MAX_VALUE else sz / rayZ
		var tX = deltaX * if (sx > 0) 1.0 - frac(fromX) else frac(fromX)
		var tY = deltaY * if (sy > 0) 1.0 - frac(fromY) else frac(fromY)
		var tZ = deltaZ * if (sz > 0) 1.0 - frac(fromZ) else frac(fromZ)
		var steps = 0
		while (tX <= 1.0 || tY <= 1.0 || tZ <= 1.0) {
			if (++steps > MAX_TRAVERSAL_STEPS) return BLOCKED
			if (tX < tY) {
				if (tX < tZ) {
					x += sx
					tX += deltaX
				} else {
					z += sz
					tZ += deltaZ
				}
			} else if (tY < tZ) {
				y += sy
				tY += deltaY
			} else {
				z += sz
				tZ += deltaZ
			}
			result = landingCell(cells, x, y, z, startX, startY, startZ, endX, endY, endZ)
			if (result != FREE) return result
		}
		return FREE
	}

	private fun landingCell(
		cells: WarpCells,
		x: Int,
		y: Int,
		z: Int,
		startX: Double,
		startY: Double,
		startZ: Double,
		endX: Double,
		endY: Double,
		endZ: Double,
	): Int {
		val info = cells.info(x, y, z)
		if (info.flags and WarpBlocks.UNKNOWN != 0) return UNKNOWN_RESULT
		if (info.aotv and PASSABLE != 0) return FREE
		if (info.aotv and FULL_CUBE != 0) return BLOCKED
		if (info.aotv and LANDING_SHAPE == 0) return FREE
		val boxes = info.boxes
		var index = 0
		while (index + 5 < boxes.size) {
			val minX = boxes[index] + x
			val minY = boxes[index + 1] + y
			val minZ = boxes[index + 2] + z
			val maxX = boxes[index + 3] + x
			val maxY = boxes[index + 4] + y
			val maxZ = boxes[index + 5] + z
			val inside = startX >= minX && startX < maxX && startY >= minY && startY < maxY && startZ >= minZ && startZ < maxZ
			if (inside || clips(minX, minY, minZ, maxX, maxY, maxZ, startX, startY, startZ, endX - startX, endY - startY, endZ - startZ)) {
				return BLOCKED
			}
			index += 6
		}
		return FREE
	}

	/** `AABB.clip(from, to).isPresent`: the segment crosses a face strictly inside (0, 1), faces grown by 1e-7. */
	private fun clips(
		minX: Double,
		minY: Double,
		minZ: Double,
		maxX: Double,
		maxY: Double,
		maxZ: Double,
		fromX: Double,
		fromY: Double,
		fromZ: Double,
		dx: Double,
		dy: Double,
		dz: Double,
	): Boolean {
		if (dx > 1.0E-7 && clipFace(minX, fromX, dx, fromY, dy, minY, maxY, fromZ, dz, minZ, maxZ)) return true
		if (dx < -1.0E-7 && clipFace(maxX, fromX, dx, fromY, dy, minY, maxY, fromZ, dz, minZ, maxZ)) return true
		if (dy > 1.0E-7 && clipFace(minY, fromY, dy, fromZ, dz, minZ, maxZ, fromX, dx, minX, maxX)) return true
		if (dy < -1.0E-7 && clipFace(maxY, fromY, dy, fromZ, dz, minZ, maxZ, fromX, dx, minX, maxX)) return true
		if (dz > 1.0E-7 && clipFace(minZ, fromZ, dz, fromX, dx, minX, maxX, fromY, dy, minY, maxY)) return true
		if (dz < -1.0E-7 && clipFace(maxZ, fromZ, dz, fromX, dx, minX, maxX, fromY, dy, minY, maxY)) return true
		return false
	}

	private fun clipFace(
		plane: Double,
		fromA: Double,
		da: Double,
		fromB: Double,
		db: Double,
		minB: Double,
		maxB: Double,
		fromC: Double,
		dc: Double,
		minC: Double,
		maxC: Double,
	): Boolean {
		val s = (plane - fromA) / da
		val pb = fromB + s * db
		val pc = fromC + s * dc
		return 0.0 < s && s < 1.0 && minB - 1.0E-7 < pb && pb < maxB + 1.0E-7 && minC - 1.0E-7 < pc && pc < maxC + 1.0E-7
	}

	/** `Mth.lerp`. */
	private fun lerp(delta: Double, start: Double, end: Double): Double = start + delta * (end - start)

	/** `Mth.frac`. */
	private fun frac(value: Double): Double = value - floor(value)

	/** `Mth.sign`. */
	private fun sign(value: Double): Int = if (value == 0.0) 0 else if (value > 0.0) 1 else -1

	private val CLOSE_FLOOR_OUTCOMES = booleanArrayOf(true, false)
	/**
	 * Aim heights tried around the planned point. Level, the transmission runs its full range on; lower, the ray meets
	 * the floor and the march stops just before it, which reaches cells nearer than the range.
	 */
	private val AIM_OFFSETS = doubleArrayOf(0.0, -0.3, 0.3, -0.6, -0.9)
	/** The predicted feet y is a whole block; a hair above keeps floor() on it. */
	private const val LANDING_Y_EPSILON = 1.0e-6
	private const val FREE = 0
	private const val BLOCKED = 1
	private const val UNKNOWN_RESULT = 2
	private const val EPSILON = 1.0e-7
	private const val MAX_TRAVERSAL_STEPS = 256
}
