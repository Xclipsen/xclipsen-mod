package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.WarpBlocks.PASSABLE
import de.xclipsen.ircbridge.automation.WarpBlocks.SUPPORT
import de.xclipsen.ircbridge.automation.WarpBlocks.UNKNOWN
import de.xclipsen.ircbridge.automation.WarpCells

/** Where the Hideonleaf bot may stand or land: never in one of its [HideonleafNoGoZones]. */
internal object HideonleafStands {
	/** Standing y after falling from (x, y, z), or null when the fall hits something odd or unknown or in a no-go zone. */
	fun settle(cells: WarpCells, x: Int, y: Int, z: Int, maxFall: Int = MAX_SETTLE_FALL): Int? {
		if (HideonleafNoGoZones.contains(x, z)) return null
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

	/** Feet (x, y, z) stand on support with room for the head, outside every [HideonleafNoGoZones] zone. */
	fun isStandable(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
		if (HideonleafNoGoZones.contains(x, z)) return false
		val feet = cells.flags(x, y, z)
		val head = cells.flags(x, y + 1, z)
		val below = cells.flags(x, y - 1, z)
		if ((feet or head or below) and UNKNOWN != 0) return false
		return feet and PASSABLE != 0 && head and PASSABLE != 0 && below and SUPPORT != 0
	}

	private const val MAX_SETTLE_FALL = 24
}
