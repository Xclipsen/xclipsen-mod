package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpCells

/**
 * The [cells] an etherwarp of the walker casts its ray through: a ladder stops it. Whether it does on Hypixel is not measured
 * (none of the etherwarps in docs/hideonleaf-planner.md went past one; `/xclipsen dev path course` tries it), so no warp may
 * need either answer.
 */
internal class LadderRays private constructor(private val cells: WarpCells) : WarpCells {
	override fun info(x: Int, y: Int, z: Int): WarpBlockInfo = cells.info(x, y, z)

	override fun flags(x: Int, y: Int, z: Int): Int {
		val flags = cells.flags(x, y, z)
		// Of what the feet climb only a ladder has a plate.
		return if (flags and WarpBlocks.CLIMB != 0 && cells.info(x, y, z).boxes.isNotEmpty()) flags and WarpBlocks.ETHER_PASS.inv() else flags
	}

	override fun mayHaveLava(chunkX: Int, chunkZ: Int): Boolean = cells.mayHaveLava(chunkX, chunkZ)

	companion object {
		fun of(cells: WarpCells): WarpCells = cells as? LadderRays ?: LadderRays(cells)
	}
}
