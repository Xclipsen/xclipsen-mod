package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos

/**
 * An instant transmission as a move of the way itself (pure, any thread): from feet that stand, up onto a ledge, over a gap or past
 * what bars the way. With the AOTV the walk finds its warps along the way on foot ([HopScan]), and there is always another one. One
 * whose mana is scarce ([WarpGear.isRare]) hardly ever lies on that way: where the detour begins the feet are long somewhere else.
 *
 * [price]: what one costs in blocks of running, its mana included. A way has one of them: the mana for a second is not back by then.
 */
internal class WalkWarp(private val cells: WarpCells, private val range: Double, val price: Double, private val skip: (Long) -> Boolean) {
	/** Blocks one leads on at most. */
	val reach: Double = range + EtherwarpHops.TRANSMISSION_BEYOND
	private val rotation = FloatArray(2)

	/**
	 * Calls [found] with where one begins and lands for every cell beyond the edge or wall that ends the ground of standing cell [edge]
	 * in [direction], as long as that [improves] the way there. A ledge is only in sight from a few blocks before it: it begins on
	 * [edge] or behind it, where the way [leads].
	 */
	fun over(edge: Long, direction: Int, leads: (Long) -> Boolean, improves: (Long) -> Boolean, found: (from: Long, to: Long) -> Unit) {
		val dx = WalkCells.DIRECTIONS_X[direction]
		val dz = WalkCells.DIRECTIONS_Z[direction]
		for (far in 1..reach.toInt()) for (up in -DOWN..range.toInt()) {
			val to = BlockPos.offset(edge, dx * far, up, dz * far)
			if (!WalkCells.standable(cells, to) || !improves(to) || skip(to)) continue
			for (back in 0..BACK) {
				val from = BlockPos.offset(edge, -dx * back, 0, -dz * back)
				if (!leads(from)) break
				if (!lands(from, to)) continue
				found(from, to)
				break
			}
		}
	}

	/** Also from feet that did not come to rest right in the middle of [from]. */
	private fun lands(from: Long, to: Long): Boolean {
		val y = WalkCells.feetY(cells, from)
		return ASIDE_X.indices.all { index ->
			val x = BlockPos.getX(from) + 0.5 + ASIDE_X[index]
			val z = BlockPos.getZ(from) + 0.5 + ASIDE_Z[index]
			!EtherwarpHops.transmissionDistance(cells, x, y, z, to, range).isNaN() && EtherwarpHops.aimTransmission(cells, x, y, z, to, range, rotation) != null
		}
	}

	companion object {
		/** Kind of a path's move by such a warp, beside [WalkCells.WALK] and the others. */
		const val WARP = 8

		/** Blocks of a path it counts as: about what is run in its time and for its mana. */
		const val LENGTH = 16.0

		private const val DOWN = 3
		private const val BACK = 3
		private val ASIDE_X = doubleArrayOf(0.0, 0.2, -0.2, 0.2, -0.2)
		private val ASIDE_Z = doubleArrayOf(0.0, 0.2, 0.2, -0.2, -0.2)
	}
}
