package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.hideonleaf.HideonleafAotvFlags.BARS
import de.xclipsen.ircbridge.hideonleaf.HideonleafAotvFlags.BOTTOM_SLAB
import de.xclipsen.ircbridge.hideonleaf.HideonleafAotvFlags.EXACT
import de.xclipsen.ircbridge.hideonleaf.HideonleafAotvFlags.FULL_CUBE
import de.xclipsen.ircbridge.hideonleaf.HideonleafAotvFlags.LANDING_SHAPE
import de.xclipsen.ircbridge.hideonleaf.HideonleafAotvFlags.PANE
import de.xclipsen.ircbridge.hideonleaf.HideonleafAotvFlags.PASSABLE
import de.xclipsen.ircbridge.hideonleaf.HideonleafAotvFlags.TALL
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Instant transmission (AOTV right click) landing prediction, ported from shizo's AotvUtils.predictTeleport:
 * a 0.01-step obstacle march along the eye ray, then whole-block steps 1..k that each need a clear vanilla-style
 * line of sight from the eye, floor tracking, a one-block drop when the body fits lower, and a 0.6×1.8 body
 * collision test against the real collision boxes. Shortened teleports are normal; unknown cells abort (null).
 */
internal object HideonleafAotv {
	fun predict(
		cells: HideonleafCells,
		startX: Double,
		startY: Double,
		startZ: Double,
		eyeHeight: Double,
		dx: Double,
		dy: Double,
		dz: Double,
		distance: Double,
	): DoubleArray? {
		val startCell = cells.info(floor(startX).toInt(), floor(startY).toInt(), floor(startZ).toInt())
		if (startCell.flags and HideonleafBlocks.UNKNOWN != 0) return null
		if ((startCell.aotv and BARS != 0 && startY == floor(startY)) || startCell.aotv and TALL != 0) return null

		val eyeX = startX
		val eyeY = startY + eyeHeight
		val eyeZ = startZ
		var k = floor(distance).toInt()
		var cellX = Int.MIN_VALUE
		var cellY = Int.MIN_VALUE
		var cellZ = Int.MIN_VALUE
		var block = startCell
		for (i in 0..(distance * 100).toInt()) {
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
				if (block.flags and HideonleafBlocks.UNKNOWN != 0) return null
			}
			if (block.aotv and PASSABLE != 0 || block.aotv and FULL_CUBE != 0) continue
			val passesShape = block.aotv and (BOTTOM_SLAB or PANE or EXACT) != 0 &&
				!boxesContain(block.boxes, px - bx, py - by, pz - bz)
			if (!passesShape) {
				k = floor(t).toInt()
				break
			}
		}

		var landing: DoubleArray? = null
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
			if (landingRayBlocked(cells, eyeX, eyeY, eyeZ, tx, ty, tz)) break
			if (!closeFloorY.isNaN() && y < closeFloorY) break
			val below = cells.info(tx, ty - 1, tz)
			if (below.flags and HideonleafBlocks.UNKNOWN != 0) break
			if (below.aotv and PASSABLE == 0 && below.aotv and FULL_CUBE != 0 && noCollision(cells, x, y, z)) {
				if (py - y < 0.31) closeFloorY = y
			}
			if (below.aotv and PASSABLE != 0 && noCollision(cells, x, y - 1.0, z)) {
				if (!landingRayBlocked(cells, eyeX, eyeY, eyeZ, tx, ty - 1, tz)) y -= 1.0
			}
			if (!noCollision(cells, x, y, z)) {
				if (onlyPaneHeadCollision(cells, x, y, z)) continue
				break
			}
			landing = doubleArrayOf(x, y, z)
		}
		return landing
	}

	private fun boxesContain(boxes: DoubleArray, x: Double, y: Double, z: Double): Boolean {
		var index = 0
		while (index + 5 < boxes.size) {
			if (x >= boxes[index] && x < boxes[index + 3] && y >= boxes[index + 1] && y < boxes[index + 4] &&
				z >= boxes[index + 2] && z < boxes[index + 5]
			) {
				return true
			}
			index += 6
		}
		return false
	}

	/** Whether the 0.6×1.8 body at feet (x, y, z) overlaps any collision box; unknown cells count as blocked. */
	fun noCollision(cells: HideonleafCells, x: Double, y: Double, z: Double): Boolean {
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
					if (info.flags and HideonleafBlocks.UNKNOWN != 0) return false
					val boxes = info.boxes
					var index = 0
					while (index + 5 < boxes.size) {
						if (minX < cx + boxes[index + 3] - EPSILON && maxX > cx + boxes[index] + EPSILON &&
							minY < cy + boxes[index + 4] - EPSILON && maxY > cy + boxes[index + 1] + EPSILON &&
							minZ < cz + boxes[index + 5] - EPSILON && maxZ > cz + boxes[index + 2] + EPSILON
						) {
							return false
						}
						index += 6
					}
				}
			}
		}
		return true
	}

	private fun onlyPaneHeadCollision(cells: HideonleafCells, x: Double, y: Double, z: Double): Boolean {
		val minX = x - 0.3
		val minY = y
		val minZ = z - 0.3
		val maxX = x + 0.3
		val maxY = y + 1.8
		val maxZ = z + 0.3
		var found = false
		for (cx in floor(minX).toInt()..floor(maxX).toInt()) {
			for (cy in floor(minY).toInt() - 1..floor(maxY).toInt()) {
				for (cz in floor(minZ).toInt()..floor(maxZ).toInt()) {
					val info = cells.info(cx, cy, cz)
					val boxes = info.boxes
					var index = 0
					while (index + 5 < boxes.size) {
						val boxMinY = cy + boxes[index + 1]
						val intersects = minX < cx + boxes[index + 3] && maxX > cx + boxes[index] &&
							minY < cy + boxes[index + 4] && maxY > boxMinY &&
							minZ < cz + boxes[index + 5] && maxZ > cz + boxes[index + 2]
						if (intersects) {
							if (info.aotv and PANE == 0 || boxMinY < minY + 1.0) return false
							found = true
						}
						index += 6
					}
				}
			}
		}
		return found
	}

	/**
	 * Vanilla-like block traversal from the eye to the centre of the target cell, stopping at full cubes or the real
	 * boxes of landing shapes (chests, slabs, stairs, end portal frames). Unknown cells block.
	 */
	private fun landingRayBlocked(cells: HideonleafCells, startX: Double, startY: Double, startZ: Double, targetX: Int, targetY: Int, targetZ: Int): Boolean {
		val endX = targetX + 0.5
		val endY = targetY + 0.5
		val endZ = targetZ + 0.5
		val dirX = endX - startX
		val dirY = endY - startY
		val dirZ = endZ - startZ
		if (dirX == 0.0 && dirY == 0.0 && dirZ == 0.0) return false
		// Extend both ends like BlockGetter.traverseBlocks so grid corners resolve the same way.
		val rayStartX = startX - dirX * 1.0e-7
		val rayStartY = startY - dirY * 1.0e-7
		val rayStartZ = startZ - dirZ * 1.0e-7
		val rayX = dirX * (1.0 + 2.0e-7)
		val rayY = dirY * (1.0 + 2.0e-7)
		val rayZ = dirZ * (1.0 + 2.0e-7)
		var x = floor(rayStartX).toInt()
		var y = floor(rayStartY).toInt()
		var z = floor(rayStartZ).toInt()
		val sx = if (rayX > 0.0) 1 else if (rayX < 0.0) -1 else 0
		val sy = if (rayY > 0.0) 1 else if (rayY < 0.0) -1 else 0
		val sz = if (rayZ > 0.0) 1 else if (rayZ < 0.0) -1 else 0
		val deltaX = if (sx == 0) Double.MAX_VALUE else sx / rayX
		val deltaY = if (sy == 0) Double.MAX_VALUE else sy / rayY
		val deltaZ = if (sz == 0) Double.MAX_VALUE else sz / rayZ
		var tX = firstCrossing(rayStartX, sx, deltaX)
		var tY = firstCrossing(rayStartY, sy, deltaY)
		var tZ = firstCrossing(rayStartZ, sz, deltaZ)
		repeat(MAX_TRAVERSAL_STEPS) {
			val info = cells.info(x, y, z)
			if (info.flags and HideonleafBlocks.UNKNOWN != 0) return true
			if (info.aotv and PASSABLE == 0) {
				if (info.aotv and FULL_CUBE != 0) return true
				if (info.aotv and LANDING_SHAPE != 0 && segmentHitsBoxes(info.boxes, x, y, z, startX, startY, startZ, dirX, dirY, dirZ)) return true
			}
			if (tX > 1.0 && tY > 1.0 && tZ > 1.0) return false
			when {
				tX < tY && tX < tZ -> {
					tX += deltaX
					x += sx
				}
				tY < tZ -> {
					tY += deltaY
					y += sy
				}
				else -> {
					tZ += deltaZ
					z += sz
				}
			}
		}
		return true
	}

	private fun firstCrossing(origin: Double, sign: Int, delta: Double): Double {
		if (sign == 0) return Double.MAX_VALUE
		val fraction = origin - floor(origin)
		return delta * if (sign > 0) 1.0 - fraction else fraction
	}

	private fun segmentHitsBoxes(
		boxes: DoubleArray,
		cellX: Int,
		cellY: Int,
		cellZ: Int,
		startX: Double,
		startY: Double,
		startZ: Double,
		dirX: Double,
		dirY: Double,
		dirZ: Double,
	): Boolean {
		var index = 0
		while (index + 5 < boxes.size) {
			var enter = 0.0
			var exit = 1.0
			var hit = true
			for (axis in 0..2) {
				val origin = when (axis) { 0 -> startX; 1 -> startY; else -> startZ }
				val delta = when (axis) { 0 -> dirX; 1 -> dirY; else -> dirZ }
				val offset = when (axis) { 0 -> cellX; 1 -> cellY; else -> cellZ }
				val low = offset + boxes[index + axis]
				val high = offset + boxes[index + 3 + axis]
				if (delta == 0.0) {
					if (origin < low || origin > high) {
						hit = false
						break
					}
				} else {
					val a = (low - origin) / delta
					val b = (high - origin) / delta
					enter = max(enter, min(a, b))
					exit = min(exit, max(a, b))
					if (enter > exit) {
						hit = false
						break
					}
				}
			}
			if (hit) return true
			index += 6
		}
		return false
	}

	private const val EPSILON = 1.0e-7
	private const val MAX_TRAVERSAL_STEPS = 256
}
