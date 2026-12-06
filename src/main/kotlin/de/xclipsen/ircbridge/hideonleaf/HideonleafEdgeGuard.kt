package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.floor

/**
 * Drops around the fight position. Vanilla's sneak edge protection (sneaking, on the ground) stops every self move
 * that would leave the body without support below, keys and knockback alike, and lets the player hang over an edge
 * as long as the body box still touches the support. Without sneak the smallest outward move from such a spot falls,
 * so the fight holds sneak near a drop whenever anything moves the player ([dropWithin] with a wide radius) and steps
 * in from an edge it hangs over ([dropWithin] with a small margin) before it lets go.
 *
 * A column is a drop when nothing stops a fall in it from the feet level down to [DROP_DEPTH] below the floor the
 * player stands on: a one block step down is no drop, two blocks, water, lava or unknown cells are.
 */
internal object HideonleafEdgeGuard {
	/** Deepest step below the standing floor that does not count as a drop. */
	const val DROP_DEPTH = 1

	/** True when column ([x], [z]) has no fall-stopping block from feet cell [top] + 1 down to [top] - [DROP_DEPTH]. */
	fun dropColumn(cells: WarpCells, x: Int, top: Int, z: Int): Boolean {
		var y = top + 1
		while (y >= top - DROP_DEPTH) {
			val flags = cells.flags(x, y, z)
			if (flags and WarpBlocks.UNKNOWN != 0) return true
			if (flags and (WarpBlocks.SUPPORT or WarpBlocks.TALL) != 0) return false
			y--
		}
		return true
	}

	/** True when a drop column lies under the square [x] ± [radius], [z] ± [radius] around feet at ([x], [y], [z]). */
	fun dropWithin(cells: WarpCells, x: Double, y: Double, z: Double, radius: Double): Boolean {
		val top = floorRow(y)
		for (bx in floor(x - radius).toInt()..floor(x + radius).toInt()) {
			for (bz in floor(z - radius).toInt()..floor(z + radius).toInt()) {
				if (dropColumn(cells, bx, top, bz)) return true
			}
		}
		return false
	}

	/**
	 * Where to step in from an edge: the centre (x, z) of the nearest column without a drop among the feet column and
	 * its eight neighbours, or null when all of them are drops.
	 */
	fun stepInTarget(cells: WarpCells, x: Double, y: Double, z: Double): DoubleArray? {
		val top = floorRow(y)
		val cx = floor(x).toInt()
		val cz = floor(z).toInt()
		var best: DoubleArray? = null
		var bestDistance = Double.MAX_VALUE
		for (bx in cx - 1..cx + 1) {
			for (bz in cz - 1..cz + 1) {
				if (dropColumn(cells, bx, top, bz)) continue
				val dx = bx + 0.5 - x
				val dz = bz + 0.5 - z
				val distance = dx * dx + dz * dz
				if (distance < bestDistance) {
					bestDistance = distance
					best = doubleArrayOf(bx + 0.5, bz + 0.5)
				}
			}
		}
		return best
	}

	/** Row of the block the feet rest on (feet at 64.0 stand on row 63, on a bottom slab at 63.5 on the slab's row 63). */
	private fun floorRow(y: Double): Int = floor(y - FLOOR_EPSILON).toInt()

	private const val FLOOR_EPSILON = 1.0E-3
}
