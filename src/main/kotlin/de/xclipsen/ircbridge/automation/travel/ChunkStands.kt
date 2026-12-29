package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlockInfo
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.BlockPos
import java.io.IOException

/**
 * [cells] in and right around one chunk at a time ([moveTo]), from height [low] on: every block is looked up once, while whoever reads the
 * chunk asks for most of them again and again. One thread.
 */
internal class NearCells(private val cells: WarpCells, private val low: Int, high: Int) : WarpCells {
	private val height = high - low + 1
	private val known = arrayOfNulls<WarpBlockInfo>(WIDTH * WIDTH * height)
	private var fromX = 0
	private var fromZ = 0

	/** From now on chunk ([chunkX], [chunkZ]). */
	fun moveTo(chunkX: Int, chunkZ: Int) {
		known.fill(null)
		fromX = (chunkX shl 4) - BESIDE
		fromZ = (chunkZ shl 4) - BESIDE
	}

	override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
		val at = index(x, y, z)
		return if (at < 0) cells.info(x, y, z) else known[at] ?: cells.info(x, y, z).also { known[at] = it }
	}

	override fun mayHaveLava(chunkX: Int, chunkZ: Int): Boolean = cells.mayHaveLava(chunkX, chunkZ)

	/** The block there is known already. */
	fun put(x: Int, y: Int, z: Int, info: WarpBlockInfo) {
		val at = index(x, y, z)
		if (at >= 0) known[at] = info
	}

	private fun index(x: Int, y: Int, z: Int): Int {
		val column = x - fromX
		val row = z - fromZ
		return if (column in 0 until WIDTH && row in 0 until WIDTH && y - low in 0 until height) (row * WIDTH + column) * height + y - low else -1
	}

	private companion object {
		const val BESIDE = 3
		const val WIDTH = 16 + 2 * BESIDE
	}
}

/** [cells] that look up every block once, for a search: it asks for most of them hundreds of times, and each look is a long one. One thread. */
internal class KeptCells(val cells: WarpCells) : WarpCells {
	private val cubes = Long2ObjectOpenHashMap<Array<WarpBlockInfo?>>()
	/** The cubes asked for last, by their place among those around. */
	private val near = arrayOfNulls<Array<WarpBlockInfo?>>(NEAR * NEAR * NEAR)
	private val nearKeys = LongArray(NEAR * NEAR * NEAR)

	override fun info(x: Int, y: Int, z: Int): WarpBlockInfo {
		val key = BlockPos.asLong(x shr BITS, y shr BITS, z shr BITS)
		val slot = ((y shr BITS and NEAR - 1) * NEAR + (z shr BITS and NEAR - 1)) * NEAR + (x shr BITS and NEAR - 1)
		val cube = near[slot].takeIf { nearKeys[slot] == key } ?: cube(key).also {
			near[slot] = it
			nearKeys[slot] = key
		}
		val at = (((y and SIZE - 1) shl BITS) + (z and SIZE - 1) shl BITS) + (x and SIZE - 1)
		return cube[at] ?: cells.info(x, y, z).also { cube[at] = it }
	}

	private fun cube(key: Long): Array<WarpBlockInfo?> = cubes.get(key) ?: arrayOfNulls<WarpBlockInfo>(SIZE * SIZE * SIZE).also { cubes.put(key, it) }

	override fun flagsBeside(x: Int, y: Int, z: Int): Int = cells.flagsBeside(x, y, z)

	override fun mayHaveLava(chunkX: Int, chunkZ: Int): Boolean = cells.mayHaveLava(chunkX, chunkZ)

	private companion object {
		const val BITS = 3
		const val SIZE = 1 shl BITS
		/** Cubes in a row that are kept at hand. */
		const val NEAR = 4
	}
}

/**
 * Every place in one chunk where a body can be ([LiquidCells.kind]) and how far each column is open around it, in arrays of
 * small numbers: what [GoalField] needs of the blocks, whatever the body can do. Read once from the chunk (about a millisecond).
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
	private val penalties: ShortArray,
	private val firstGap: IntArray,
	private val lows: ShortArray,
	private val highs: ShortArray,
	/** The lowest block of each gap, or its floor, that does harm to a body coming down there: water too. */
	private val harms: ShortArray,
	/** Where a body that falls through each gap ends: in its water, or on its floor; [NOWHERE] where that does harm. */
	private val ends: ShortArray,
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

	/** A body that steps up or down between the place and one beside it, the higher of them in cell [high], has room for its head over the place. */
	fun fits(stand: Int, high: Int): Boolean = top(stand) > high || top(stand) == high && has(stand, ROOM)

	fun has(stand: Int, trait: Int): Boolean = traits[stand].toInt() and trait != 0

	/** It has the places of [other], of the same chunk, and is open where that is. */
	fun looksLike(other: ChunkStands): Boolean =
		first.contentEquals(other.first) && cellY.contentEquals(other.cellY) && firstGap.contentEquals(other.firstGap) && lows.contentEquals(other.lows) && highs.contentEquals(other.highs)

	/** Nothing in here differs from [other], of the same chunk. */
	fun sameAs(other: ChunkStands): Boolean =
		first.contentEquals(other.first) && cellY.contentEquals(other.cellY) && feet16.contentEquals(other.feet16) && gap.contentEquals(other.gap) && traits.contentEquals(other.traits) &&
			penalties.contentEquals(other.penalties) && firstGap.contentEquals(other.firstGap) && lows.contentEquals(other.lows) && highs.contentEquals(other.highs) && harms.contentEquals(other.harms) && ends.contentEquals(other.ends)

	/** What it costs to stand there beyond the way ([GoalField.units]). */
	fun penalty(stand: Int): Int = penalties[stand].toInt()

	/** The cells of all places with [trait]. */
	inline fun forEach(trait: Int, visit: (x: Int, y: Int, z: Int, stand: Int) -> Unit) {
		for (stand in 0 until size) if (has(stand, trait)) visit((chunkX shl 4) + (column(stand) and 15), y(stand), (chunkZ shl 4) + (column(stand) shr 4), stand)
	}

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

	/** A body that comes down in [column] from height [y] ends on a floor no lower than [lowest], and nothing does it harm. */
	fun isFloored(column: Int, y: Int, lowest: Int): Boolean {
		for (gap in firstGap[column] until firstGap[column + 1]) if (lows[gap] <= y) return highs[gap] < y || lows[gap] >= lowest && harms[gap] > y
		// Under the lowest one is only rock.
		return true
	}

	/**
	 * How deep a body falls that misses its landing in [column] at height [y] ([WalkCells.missHarmless]): blocks, 0 where a wall holds it, and
	 * [ENDLESS] where it would come to harm.
	 */
	fun fall(column: Int, y: Int): Int {
		for (gap in firstGap[column] until firstGap[column + 1]) if (lows[gap] <= y) return if (highs[gap] < y) 0 else if (ends[gap].toInt() == NOWHERE) ENDLESS else maxOf(y - ends[gap], 0)
		return 0
	}

	/** From place [y] of [column] up to [high] nothing does harm, whatever lies between. */
	fun isClear(column: Int, y: Int, high: Int): Boolean {
		for (gap in firstGap[column] until firstGap[column + 1]) {
			if (harms[gap] <= high) return false
			if (lows[gap] <= y) return true
		}
		return true
	}

	/** Somewhere from height [y] on, no higher than [high], [column] is open for a body. */
	fun hasRoom(column: Int, y: Int, high: Int): Boolean {
		for (gap in firstGap[column] until firstGap[column + 1]) if (lows[gap] <= high + 1 && highs[gap] > maxOf(lows[gap].toInt(), y)) return true
		return false
	}

	/** Everything in here but the chunk's place, as small numbers, by kind ([IslandFile]). */
	fun write(sinks: Array<IslandFile.Sink>) {
		for (column in 0 until 256) {
			sinks[GAPS].put(firstGap[column + 1] - firstGap[column])
			var stand = first[column + 1]
			for (gap in firstGap[column] until firstGap[column + 1]) {
				val low = lows[gap].toInt()
				val above = if (gap == firstGap[column]) MOST_Y else lows[gap - 1].toInt()
				sinks[LOWS].put(above - low)
				sinks[HIGHS].put(if (highs[gap].toInt() == OPEN) 0 else highs[gap] - low + 1)
				sinks[HARMS].put(if (harms[gap].toInt() == OPEN) 0 else harms[gap] - low + 2)
				sinks[ENDS].put(if (ends[gap].toInt() == NOWHERE) 0 else ends[gap] - low + 2)
				val last = stand
				while (stand > first[column] && this.gap[stand - 1].toInt() == gap) stand--
				sinks[STANDS].put(last - stand)
				for (at in stand until last) {
					sinks[HEIGHTS].put(cellY[at] - if (at == stand) low else cellY[at - 1] + 1)
					sinks[FEET].putSigned(feet16[at] - 16 * cellY[at])
					sinks[TRAITS].put(traits[at].toInt())
					sinks[PENALTIES].put(penalties[at].toInt())
				}
			}
		}
	}

	companion object {
		/** The kinds of numbers of [write]. */
		private const val GAPS = 0
		private const val LOWS = 1
		private const val HIGHS = 2
		private const val HARMS = 3
		private const val ENDS = 4
		private const val STANDS = 5
		private const val HEIGHTS = 6
		private const val FEET = 7
		private const val TRAITS = 8
		private const val PENALTIES = 9
		const val KINDS = 10
		/** No block is as high. */
		private const val MOST_Y = 2_048
		private const val MOST_HEIGHT = 2 * MOST_Y

		const val WET = 1
		const val STAIR = 2
		/** A ladder, a vine or a trapdoor is near enough that a climb may begin there ([WalkClimb.from]). */
		const val CLIMB = 4
		/** The block over the highest open one leaves some room under it, a top slab for one. */
		const val ROOM = 8
		/** Much deeper than any fall. */
		const val ENDLESS = 32_000

		/** Reads chunk ([chunkX], [chunkZ]) of [cells] between heights [low] and [high]: over it is only air, under it nothing. */
		fun read(cells: WarpCells, chunkX: Int, chunkZ: Int, low: Int, high: Int): ChunkStands {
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
			val harms = IntArrayList()
			val ends = IntArrayList()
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
					var harm = bottom - 1
					while (harm <= minOf(top, high) && (if (harm < low) WarpBlocks.UNKNOWN else flags[harm - low]) and BAD == 0) harm++
					harms.add(if (harm > minOf(top, high)) OPEN else harm)
					var end = minOf(top, high)
					while (end >= bottom && flags[end - low] and WarpBlocks.WATER == 0) end--
					ends.add(if (end >= bottom || bottom > low && flags[end - low] and (WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL) == 0) end else NOWHERE)
					if (top == bottom) continue
					val roof = if (y > high) null else cells.info(x, y, z)
					val room = if (roof != null && roof.flags and (WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL) == 0 && roof.bottom > 0.0) ROOM else 0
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
						if (!wet && mayClimb(cells, x, at, z)) trait = trait or CLIMB
						traits.add(trait or room)
						penalties.add(GoalField.units(WalkCells.extra(cells, x, at, z, wet)).coerceAtMost(Short.MAX_VALUE.toInt()))
					}
				}
				// The highest gap first: most looks are from above.
				var last = lows.size - 1
				while (columnGaps < last) {
					lows.set(columnGaps, lows.set(last, lows.getInt(columnGaps)))
					highs.set(columnGaps, highs.set(last, highs.getInt(columnGaps)))
					harms.set(columnGaps, harms.set(last, harms.getInt(columnGaps)))
					ends.set(columnGaps, ends.set(last, ends.getInt(columnGaps)))
					columnGaps++
					last--
				}
				for (stand in first[column] until ys.size) gaps.set(stand, firstGap[column] + lows.size - 1 - gaps.getInt(stand))
			}
			first[256] = ys.size
			firstGap[256] = lows.size
			return ChunkStands(
				chunkX, chunkZ, first, bytes(columns), shorts(ys), shorts(feet), shorts(gaps), bytes(traits), shorts(penalties), firstGap, shorts(lows), shorts(highs), shorts(harms), shorts(ends),
			)
		}

		/** What [write] wrote of chunk ([chunkX], [chunkZ]); whatever cannot be is an [IOException]. */
		fun read(sources: List<IslandFile.Source>, chunkX: Int, chunkZ: Int): ChunkStands {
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
			val harms = IntArrayList()
			val ends = IntArrayList()
			for (column in 0 until 256) {
				var above = MOST_Y
				val count = sources[GAPS].take(MOST_HEIGHT)
				repeat(count) {
					val low = above - sources[LOWS].take(MOST_HEIGHT)
					if (low < -MOST_Y) throw IOException("too deep")
					val high = sources[HIGHS].take(MOST_HEIGHT).let { if (it == 0) OPEN else low + it - 1 }
					if (high < low || high >= above && (high != OPEN || above != MOST_Y)) throw IOException("one gap in another")
					lows.add(low)
					highs.add(high)
					harms.add(sources[HARMS].take(MOST_HEIGHT).let { if (it == 0) OPEN else low + it - 2 })
					ends.add(sources[ENDS].take(MOST_HEIGHT).let { if (it == 0) NOWHERE else low + it - 2 })
					// The places are from the lowest one up, the gaps from the highest one down.
					val from = first[column]
					var y = low
					val places = sources[STANDS].take(MOST_HEIGHT)
					repeat(places) { place ->
						y += sources[HEIGHTS].take(MOST_HEIGHT)
						if (y > minOf(high, MOST_Y)) throw IOException("a place in a wall")
						val at = from + place
						columns.add(at, column)
						ys.add(at, y)
						feet.add(at, 16 * y + sources[FEET].takeSigned(MOST_FEET))
						gaps.add(at, lows.size - 1)
						traits.add(at, sources[TRAITS].take(WET or STAIR or CLIMB or ROOM))
						penalties.add(at, sources[PENALTIES].take(Short.MAX_VALUE.toInt()))
						y++
					}
					above = low
				}
				if (ys.size > MOST_PLACES) throw IOException("${ys.size} places in a chunk")
				first[column + 1] = ys.size
				firstGap[column + 1] = lows.size
			}
			return ChunkStands(
				chunkX, chunkZ, first, bytes(columns), shorts(ys), shorts(feet), shorts(gaps), bytes(traits), shorts(penalties), firstGap, shorts(lows), shorts(highs), shorts(harms), shorts(ends),
			)
		}

		/** The feet from their cell on, in sixteenths. */
		private const val MOST_FEET = 64
		/** [StandMap.place] counts no further. */
		private const val MOST_PLACES = 0xFFFF

		private fun bytes(list: IntArrayList) = ByteArray(list.size) { list.getInt(it).toByte() }

		private fun shorts(list: IntArrayList) = ShortArray(list.size) { list.getInt(it).toShort() }

		private fun mayClimb(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
			var flags = cells.flags(x, y, z) or cells.flags(x, y + 1, z)
			for (direction in 0 until 4) for (dy in -1..1) flags = flags or cells.flags(x + WalkCells.DIRECTIONS_X[direction], y + dy, z + WalkCells.DIRECTIONS_Z[direction])
			return flags and (WarpBlocks.CLIMB or WarpBlocks.HATCH) != 0
		}

		private const val BAD = WarpBlocks.UNKNOWN or WarpBlocks.HARMFUL or WarpBlocks.WATER
		/** Open up to the sky. */
		private const val OPEN = 32_000
		private const val NOWHERE = -32_000
	}
}
