package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.ints.IntArrayList
import net.minecraft.core.BlockPos

/**
 * Every place in one chunk where a body can be ([LiquidCells.kind]) and how far each column is open around it, in arrays of
 * small numbers: what [GoalField] needs of the blocks. Read once from the chunk (about a millisecond), with the climbs that
 * begin in it and what [WalkCells.penalty] says about each place.
 */
internal class ChunkStands private constructor(
	val chunkX: Int,
	val chunkZ: Int,
	/** By column (z * 16 + x), 257 of them: its first place in the arrays below, from the lowest one up. */
	private val first: IntArray,
	private val columns: ByteArray,
	private val cellY: ShortArray,
	private val feet16: ShortArray,
	private val gap: ShortArray,
	private val traits: ByteArray,
	private val penalties: ByteArray,
	private val firstGap: IntArray,
	private val lows: ShortArray,
	private val highs: ShortArray,
	/** Climbs that begin here: three numbers each, from, to (`BlockPos.asLong`) and the ticks. */
	val climbs: LongArray,
) {
	val size: Int get() = cellY.size

	fun from(column: Int): Int = first[column]

	fun column(stand: Int): Int = columns[stand].toInt() and 0xFF

	/** Height of the feet cell. */
	fun y(stand: Int): Int = cellY[stand].toInt()

	/** Height of the feet in sixteenths of a block. */
	fun feet(stand: Int): Int = feet16[stand].toInt()

	/** The highest block up to which the column is open over the place. */
	fun top(stand: Int): Int = highs[gap[stand].toInt()].toInt()

	fun has(stand: Int, trait: Int): Boolean = traits[stand].toInt() and trait != 0

	/** What it costs to stand there beyond the way, in sixteenths of a block. */
	fun penalty(stand: Int): Int = penalties[stand].toInt() and 0xFF

	/** The place in feet cell [y] of [column], or -1. */
	fun find(column: Int, y: Int): Int {
		for (stand in first[column] until first[column + 1]) if (cellY[stand].toInt() == y) return stand
		return -1
	}

	/** Blocks [y] and [y] + 1 of [column] are open for a body. */
	fun isOpen(column: Int, y: Int): Boolean {
		for (gap in firstGap[column] until firstGap[column + 1]) if (lows[gap] <= y) return highs[gap] > y
		return false
	}

	companion object {
		const val WET = 1
		const val STAIR = 2
		/** The place is at the border of a chunk nobody knows. */
		const val BORDER = 4

		/** Reads chunk ([chunkX], [chunkZ]) of [cells] between heights [low] and [high]: over it is only air, under it nothing. */
		fun read(cells: WarpCells, chunkX: Int, chunkZ: Int, low: Int, high: Int, climbs: WalkClimb?): ChunkStands {
			val first = IntArray(257)
			val firstGap = IntArray(257)
			val columns = IntArrayList()
			val ys = IntArrayList()
			val feet = IntArrayList()
			val gaps = IntArrayList()
			val traits = IntArrayList()
			val penalties = IntArrayList()
			val lows = IntArrayList()
			val highs = IntArrayList()
			val ways = it.unimi.dsi.fastutil.longs.LongArrayList()
			val lava = LavaEdges(cells)
			val flags = IntArray(high - low + 1)
			for (column in 0 until 256) {
				first[column] = ys.size
				firstGap[column] = lows.size
				val x = (chunkX shl 4) + (column and 15)
				val z = (chunkZ shl 4) + (column shr 4)
				for (y in low..high) flags[y - low] = cells.flags(x, y, z)
				var y = low
				var columnGaps = lows.size
				while (y <= high) {
					if (!WalkCells.passable(flags[y - low])) {
						y++
						continue
					}
					val bottom = y
					while (y <= high && WalkCells.passable(flags[y - low])) y++
					val top = if (y > high) OPEN else y - 1
					lows.add(bottom)
					highs.add(top)
					if (top == bottom) continue
					for (at in bottom until minOf(top, high)) {
						val here = flags[at - low]
						// In the middle of the air nobody stands.
						if (at > bottom && (here or flags[at - 1 - low]) and (WarpBlocks.WATER or WarpBlocks.SWIM_LID) == 0) continue
						if (LiquidCells.kind(cells, x, at, z) == LiquidCells.NONE) continue
						val cell = BlockPos.asLong(x, at, z)
						val wet = LiquidCells.wet(cells, cell)
						columns.add(column)
						ys.add(at)
						feet.add(Math.round(LiquidCells.feetY(cells, cell) * 16.0).toInt())
						gaps.add(lows.size - 1)
						var trait = if (wet) WET else if (WalkCells.stair(cells, cell)) STAIR else 0
						if ((x and 15 == 0 || x and 15 == 15 || z and 15 == 0 || z and 15 == 15) && atBorder(cells, x, at, z)) trait = trait or BORDER
						traits.add(trait)
						val harm = if (wet) 0.0 else LAVA[lava.ring(x, at, z)]
						penalties.add(((WalkCells.penalty(cells, x, at, z, wet) + harm) * 16.0).toInt().coerceAtMost(255))
						if (!wet) climbs?.from(x, at, z) { climb, _ ->
							ways.add(climb.from)
							ways.add(climb.to)
							ways.add(climb.ticks.toLong())
						}
					}
				}
				// The highest gap first: most looks are from above.
				var last = lows.size - 1
				while (columnGaps < last) {
					lows.set(columnGaps, lows.set(last, lows.getInt(columnGaps)))
					highs.set(columnGaps, highs.set(last, highs.getInt(columnGaps)))
					columnGaps++
					last--
				}
				for (stand in first[column] until ys.size) gaps.set(stand, firstGap[column] + lows.size - 1 - gaps.getInt(stand))
			}
			first[256] = ys.size
			firstGap[256] = lows.size
			return ChunkStands(
				chunkX, chunkZ, first, ByteArray(ys.size) { columns.getInt(it).toByte() }, shorts(ys), shorts(feet), shorts(gaps), ByteArray(ys.size) { traits.getInt(it).toByte() },
				ByteArray(ys.size) { penalties.getInt(it).toByte() }, firstGap, shorts(lows), shorts(highs), ways.toLongArray(),
			)
		}

		private fun shorts(list: IntArrayList) = ShortArray(list.size) { list.getInt(it).toShort() }

		private fun atBorder(cells: WarpCells, x: Int, y: Int, z: Int): Boolean =
			(0 until 8).any { WalkSearch.isUnknown(cells, x + WalkCells.DIRECTIONS_X[it], y, z + WalkCells.DIRECTIONS_Z[it]) }

		/** Open up to the sky. */
		private const val OPEN = 32_000
		private val LAVA = doubleArrayOf(0.0, 1.0, 0.4)
	}
}
