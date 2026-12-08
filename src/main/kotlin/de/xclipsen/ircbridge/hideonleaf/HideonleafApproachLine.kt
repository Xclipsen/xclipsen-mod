package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.floor

/**
 * The straight walk-in line of the fight approach, sampled from the feet towards the shulker at the feet level.
 *
 * A sample without support under free feet and head cells is a ledge (a drop of a block or more: air, or water or
 * lava below the floor level). The approach does not stop there: it sneaks before it gets close, and vanilla's sneak
 * edge protection (sneaking, on the ground, not moving up) keeps the player from stepping off any drop deeper than
 * the step height, so the ledge just stops the walk. Nothing beyond the first ledge is reachable, so the scan ends
 * there. Unknown cells, water at the feet or head (sneaking would wade in) and blocked feet or head cells (a wall, a
 * step up, or a harmful block such as lava or fire at the feet level, which the sneak does not stop at) remain
 * problems that keep the player where it is.
 */
internal object HideonleafApproachLine {
	/** [problem] null when the line may be walked; [ledgeAt] is the distance along it to the first ledge sample, or +inf. */
	class Result(val problem: String?, val ledgeAt: Double)

	/**
	 * Checks the line from ([x], [z]) along the unit direction ([ux], [uz]) at feet cell level [feetY], every [step]
	 * blocks up to [length].
	 */
	fun check(cells: WarpCells, x: Double, z: Double, feetY: Int, ux: Double, uz: Double, length: Double, step: Double): Result {
		var along = step
		while (along <= length + 1.0E-6) {
			val bx = floor(x + ux * along).toInt()
			val bz = floor(z + uz * along).toInt()
			val feet = cells.flags(bx, feetY, bz)
			val head = cells.flags(bx, feetY + 1, bz)
			val below = cells.flags(bx, feetY - 1, bz)
			if ((feet or head or below) and WarpBlocks.UNKNOWN != 0) return Result("unknown cells at [$bx,$feetY,$bz]", Double.POSITIVE_INFINITY)
			if ((feet or head) and WarpBlocks.WATER != 0) return Result("water at [$bx,$feetY,$bz]", Double.POSITIVE_INFINITY)
			// Sugar cane or tall grass: a stand in it catches every left click, so the walk in never goes into it.
			if ((feet or head) and WarpBlocks.SNAG != 0) return Result("sugar cane, a tall plant or vines at [$bx,$feetY,$bz]", Double.POSITIVE_INFINITY)
			if (feet and WarpBlocks.PASSABLE == 0 || head and WarpBlocks.PASSABLE == 0) {
				return Result("blocked at [$bx,$feetY,$bz]", Double.POSITIVE_INFINITY)
			}
			if (below and WarpBlocks.SUPPORT == 0) return Result(null, along)
			along += step
		}
		return Result(null, Double.POSITIVE_INFINITY)
	}
}
