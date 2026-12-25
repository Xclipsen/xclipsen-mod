package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.world.level.block.Blocks
import kotlin.math.abs

/** Where slime and portal blocks are, listed as a pad or not. */
internal fun interface PadBlocks {
	/** Their positions in a 16³ section ([SectionPos] coordinates), or null while the section is not loaded. */
	fun inSection(x: Int, y: Int, z: Int): LongArray?

	companion object {
		private val EMPTY = LongArray(0)

		val NONE = PadBlocks { _, _, _ -> EMPTY }

		/** The loaded [level], client thread only: one palette check for nearly every section. */
		fun of(level: ClientLevel): PadBlocks = PadBlocks { x, y, z ->
			val chunk = LoadedChunks.get(level, x, z) ?: return@PadBlocks null
			val section = chunk.sections.getOrNull(level.getSectionIndexFromSectionY(y))
			if (section == null || section.hasOnlyAir() || !section.maybeHas { it.block in PadBlockTypes.all }) return@PadBlocks EMPTY
			val found = LongArrayList()
			for (by in 0 until 16) for (bz in 0 until 16) for (bx in 0 until 16) {
				if (section.getBlockState(bx, by, bz).block in PadBlockTypes.all) found.add(BlockPos.asLong((x shl 4) + bx, (y shl 4) + by, (z shl 4) + bz))
			}
			found.toLongArray()
		}
	}
}

/** Apart from [PadBlocks], which the unit tests use without the game's blocks. */
private object PadBlockTypes {
	val all = setOf(Blocks.SLIME_BLOCK, Blocks.END_PORTAL, Blocks.NETHER_PORTAL, Blocks.END_GATEWAY)
}

/**
 * Keeps a trip off the pads and portals of one level (pure apart from [blocks], client thread only): the [listed] ones and
 * every slime or portal block besides, which is all there is on an island nobody mapped. [closed] cells are the pad's own
 * columns and [MARGIN] cells around: a body at Speed 500 glides 1.7 blocks once the keys are up, and a warp may land a
 * little beside its cell.
 *
 * - [plan] shows closed cells as walls, for the search, the smoothing and the choice of a warp's landing;
 * - [steer] only the pad's own columns, for the look ahead of the steering: no glide ends on a pad.
 *
 * A trip that begins inside the margin (`/warp wizard` lands 1.5 blocks beside the portal) names that cell as a stand: from
 * there every cell at least as far from the pad is open, so the first steps lead along it or away, never closer.
 */
internal class PadGuard(listed: List<TravelPad>, private val blocks: PadBlocks = PadBlocks.NONE) {
	/** Blocks of the pads, the cells of their columns a body would touch them from, and those with the margin. */
	private val pads = LongOpenHashSet()
	private val columns = LongOpenHashSet()
	private val margin = LongOpenHashSet()

	/** Sections read from [blocks], and those whose neighbours were read too. */
	private val read = LongOpenHashSet()
	private val ready = LongOpenHashSet()
	private var last = NO_SECTION
	private var unloaded = false

	init {
		for (pad in listed) for (x in pad.minX..pad.maxX) for (y in pad.minY..pad.maxY) for (z in pad.minZ..pad.maxZ) add(x, y, z)
	}

	private fun add(x: Int, y: Int, z: Int) {
		if (!pads.add(BlockPos.asLong(x, y, z))) return
		for (cy in y - BELOW..y + ABOVE) {
			columns.add(BlockPos.asLong(x, cy, z))
			for (dx in -MARGIN..MARGIN) for (dz in -MARGIN..MARGIN) {
				if (dx * dx + dz * dz <= MARGIN * MARGIN) margin.add(BlockPos.asLong(x + dx, cy, z + dz))
			}
		}
	}

	/** Before every plan: looks again at sections that were not loaded the last time. */
	fun refresh() {
		if (!unloaded) return
		unloaded = false
		ready.clear()
		last = NO_SECTION
	}

	/** Reads the section of a cell and its neighbours, whose pads may reach into it. */
	private fun look(x: Int, y: Int, z: Int) {
		val section = SectionPos.asLong(x shr 4, y shr 4, z shr 4)
		if (section == last) return
		last = section
		if (!ready.add(section)) return
		for (sx in (x shr 4) - 1..(x shr 4) + 1) for (sy in (y shr 4) - 1..(y shr 4) + 1) for (sz in (z shr 4) - 1..(z shr 4) + 1) {
			val key = SectionPos.asLong(sx, sy, sz)
			if (read.contains(key)) continue
			val found = blocks.inSection(sx, sy, sz)
			if (found == null) {
				unloaded = true
				continue
			}
			read.add(key)
			for (block in found) add(BlockPos.getX(block), BlockPos.getY(block), BlockPos.getZ(block))
		}
	}

	/** No body and no warp's landing in this cell: on a pad, in a portal, or within [MARGIN] of one. */
	fun closed(x: Int, y: Int, z: Int): Boolean {
		look(x, y, z)
		return margin.contains(BlockPos.asLong(x, y, z))
	}

	fun closed(cell: Long): Boolean = closed(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell))

	/**
	 * [cells] with every closed cell as a wall. [stands]: standing cells that count although they are closed, with the way out
	 * from there: the feet now, a goal beside a pad, the landings of the rides ([PadLink.to]) a search may take.
	 */
	fun plan(cells: WarpCells, vararg stands: Long): WarpCells = over(cells, margin, stands, null)

	/** [cells] with only the pads themselves as walls; not the one of [ride], which the feet are walking onto. */
	fun steer(cells: WarpCells, vararg stands: Long, ride: PadLink? = null): WarpCells = over(cells, columns, stands, ride)

	private fun over(cells: WarpCells, closed: LongOpenHashSet, stands: LongArray, ride: PadLink?): WarpCells {
		val open = stands.map { Stand(BlockPos.getX(it), BlockPos.getY(it), BlockPos.getZ(it)) }.filter { it.inside }
		return WarpCells { x, y, z ->
			look(x, y, z)
			val info = cells.info(x, y, z)
			when {
				// Floors and walls near a pad stay what they are: only a body must not go there.
				info.flags and WarpBlocks.PASSABLE == 0 || !closed.contains(BlockPos.asLong(x, y, z)) -> info
				ride != null && ride.pad.gap(x, z) <= MARGIN * MARGIN || open.any { it.opens(x, y, z) } -> info
				else -> WarpBlocks.UNKNOWN_INFO
			}
		}
	}

	/** Cells from column ([x], [z]) to the nearest pad block a body at height [y] would touch, squared; [FAR] beyond the margin. */
	private fun gap(x: Int, y: Int, z: Int): Int {
		var best = FAR
		for (dx in -MARGIN..MARGIN) for (dz in -MARGIN..MARGIN) {
			val gap = dx * dx + dz * dz
			if (gap >= best || gap > MARGIN * MARGIN) continue
			if ((y - ABOVE..y + BELOW).any { pads.contains(BlockPos.asLong(x + dx, it, z + dz)) }) best = gap
		}
		return best
	}

	private inner class Stand(private val x: Int, private val y: Int, private val z: Int) {
		/** The nearest pad to its feet or head. */
		private val gap = run {
			look(x, y, z)
			minOf(gap(x, y, z), gap(x, y + 1, z))
		}
		val inside get() = gap != FAR

		/** The cell is around the stand and no closer to a pad than it. */
		fun opens(cx: Int, cy: Int, cz: Int): Boolean =
			abs(cx - x) <= STAND_REACH && abs(cz - z) <= STAND_REACH && abs(cy - y) <= STAND_REACH && gap(cx, cy, cz) >= gap
	}

	companion object {
		/** Cells around a pad that stay closed (measured on the island maps: no place is lost by it; docs/travel-pads.md). */
		const val MARGIN = 2

		/** Heights of body cells that count as on a pad: from one below its block (the head in a portal) to a jump above. */
		const val BELOW = 1
		const val ABOVE = 3
		private const val STAND_REACH = 6
		private const val FAR = Int.MAX_VALUE
		private const val NO_SECTION = Long.MIN_VALUE
	}
}
