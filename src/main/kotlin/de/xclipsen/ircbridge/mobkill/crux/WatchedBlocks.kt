package de.xclipsen.ircbridge.mobkill.crux

import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.abs

/** The blocks of a [BlockWatch] round a mob that stood at ([homeX], [homeY], [homeZ]) when the fight began. Pure. */
internal class WatchedBlocks(private val watch: BlockWatch, private val homeX: Double, private val homeY: Double, private val homeZ: Double) {
	/** Those that were there before the mob did anything. */
	private val natural = LongOpenHashSet()

	/** The ones it made that stand now. */
	val now = LongOpenHashSet()

	private val height = watch.natural / 2

	/** Once, before the first hit. */
	fun remember(cells: WarpCells) {
		for (x in Mth.floor(homeX) - watch.natural..Mth.floor(homeX) + watch.natural) for (z in Mth.floor(homeZ) - watch.natural..Mth.floor(homeZ) + watch.natural) {
			for (y in Mth.floor(homeY) - height..Mth.floor(homeY) + height) if (watch.block.matches(cells.info(x, y, z).name)) natural.add(BlockPos.asLong(x, y, z))
		}
	}

	/** Looks again, with the mob at ([x], [y], [z]) by now: it may have risen or jumped away. */
	fun look(cells: WarpCells, x: Double, y: Double, z: Double) {
		now.clear()
		for (bx in Mth.floor(x) - watch.radius..Mth.floor(x) + watch.radius) for (bz in Mth.floor(z) - watch.radius..Mth.floor(z) + watch.radius) {
			// Nobody looked beyond that before the fight: what is there may be the island's.
			if (abs(bx - Mth.floor(homeX)) > watch.natural || abs(bz - Mth.floor(homeZ)) > watch.natural) continue
			for (by in Mth.floor(minOf(y, homeY)) - watch.below..Mth.floor(maxOf(y, homeY)) + watch.above) {
				if (abs(by - Mth.floor(homeY)) > height || !watch.block.matches(cells.info(bx, by, bz).name)) continue
				val block = BlockPos.asLong(bx, by, bz)
				if (!natural.contains(block)) now.add(block)
			}
		}
	}
}
