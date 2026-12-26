package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.phys.AABB

/**
 * The cells other players' bodies cover when last looked at (pure): [over] shows them as walls, nothing to stand on, walk
 * through or see past. The walker rates a spot's sight with it and plans the way around a player who holds the
 * walk up.
 */
internal class PlayerCells {
	private val cells = LongOpenHashSet()

	/**
	 * The cells of the hitboxes [others]; never one [own], the walking player's own hitbox, covers: they stand there. But
	 * the column another player stands in stays a wall for one who only touches it, or the way around a player the feet
	 * already press against would lead through them again.
	 */
	fun set(others: List<AABB>, own: AABB) {
		cells.clear()
		for (box in others) forEach(box) { cells.add(it) }
		if (cells.isEmpty()) return
		forEach(own) { cell -> if (standsIn(own, cell) || others.none { standsIn(it, cell) }) cells.remove(cell) }
	}

	private fun standsIn(box: AABB, cell: Long): Boolean =
		Mth.floor((box.minX + box.maxX) / 2) == BlockPos.getX(cell) && Mth.floor((box.minZ + box.maxZ) / 2) == BlockPos.getZ(cell)

	/** As it is now, for the planner's thread. */
	fun copy(): PlayerCells = PlayerCells().also { it.cells.addAll(cells) }

	fun over(world: WarpCells): WarpCells = object : WarpCells {
		override fun info(x: Int, y: Int, z: Int): WarpBlockInfo =
			if (cells.contains(BlockPos.asLong(x, y, z))) WarpBlocks.UNKNOWN_INFO else world.info(x, y, z)

		override fun mayHaveLava(chunkX: Int, chunkZ: Int): Boolean = world.mayHaveLava(chunkX, chunkZ)
	}

	private inline fun forEach(box: AABB, action: (Long) -> Unit) {
		for (x in Mth.floor(box.minX)..Mth.floor(box.maxX)) for (y in Mth.floor(box.minY)..Mth.floor(box.maxY)) for (z in Mth.floor(box.minZ)..Mth.floor(box.maxZ)) {
			action(BlockPos.asLong(x, y, z))
		}
	}
}
