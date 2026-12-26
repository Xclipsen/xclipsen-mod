package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.BlockPos
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** The [ChunkStands] of a part of the world, by chunk. */
internal class StandMap(private val fromX: Int, private val fromZ: Int, private val width: Int, private val chunks: Array<ChunkStands?>) {
	val size: Int get() = chunks.size

	fun chunk(index: Int): ChunkStands? = chunks[index]

	fun index(chunkX: Int, chunkZ: Int): Int {
		val column = chunkX - fromX
		val row = chunkZ - fromZ
		return if (column in 0 until width && row >= 0 && row * width + column < chunks.size) row * width + column else -1
	}
}

/**
 * What the way to the goal costs at least, from every place on the map ([StandMap]) that leads there: a guide for [WalkSearch], which
 * then looks at little more than the way itself, and knows at once when no way leads there at all.
 *
 * Searched backwards from the goal over all moves of [LiquidCells.move], [WalkClimb] and [WalkLeap], each one judged only by
 * the heights of the floors and the open air over them, never by what it does not know: it may take a move for possible that is
 * none, but not the other way round, and it never takes one for dearer than the search does. So the search with it finds what
 * it finds without it. What it has not reached is infinitely far away.
 */
internal class GoalField(private val map: StandMap, private val physics: WalkPhysics, water: Water?, moveCost: Double) {
	/** What water costs at least, in blocks of running: a block through it, going in, and coming out. */
	class Water(val block: Double, val into: Double, val out: Double)

	private val run = physics.runSpeed
	private val dry = water == null
	private val wetBlock = sixteenths(max(1.0, water?.block ?: 1.0))
	private val wetDiagonal = sixteenths(max(1.0, water?.block ?: 1.0) * SQRT2)
	private val into = sixteenths(water?.into ?: 0.0)
	private val out = sixteenths(water?.out ?: 0.0)
	private val climbCost = run * moveCost

	private val step = ceil(physics.stepHeight * 16.0).toInt()
	private val reach = max(step, ceil(physics.jumpReach * 16.0).toInt())
	private val stairReach = max(reach, step + 8)
	private val deepest = physics.maxDrop + 1
	private val jump = sixteenths(WalkSearch.JUMP_TICKS * run)
	private val stepUp = max(16, sixteenths(WalkSearch.STEP_TICKS * run))
	private val stairUp = max(16, sixteenths(WalkSearch.STAIR_TICKS * run))
	/** By half blocks: what a drop costs besides its length. */
	private val drops = IntArray(2 * deepest + 4) { sixteenths(physics.dropTicks(it / 2.0) * run) }

	private val costs = arrayOfNulls<IntArray>(map.size)
	/** Places by what they cost, a block apart: no move is shorter, so what lies in one row is final once it is its turn. */
	private val rows = ArrayList<IntArrayList?>()
	private var row = 0
	private val climbs = Long2ObjectOpenHashMap<LongArray>()

	/** Places looked at. */
	var settled = 0
		private set

	init {
		for (index in 0 until map.size) {
			val ways = map.chunk(index)?.climbs ?: continue
			for (at in ways.indices step 3) climbs.merge(ways[at + 1], longArrayOf(ways[at], ways[at + 2])) { a, b -> a + b }
		}
	}

	/** The way goes on from [cell] at [cost] (blocks): the goal itself, one that will do instead, or one that leads on into the unknown. */
	fun begin(cell: Long, cost: Double) {
		val index = map.index(BlockPos.getX(cell) shr 4, BlockPos.getZ(cell) shr 4)
		val chunk = if (index < 0) null else map.chunk(index)
		val stand = chunk?.find(column(BlockPos.getX(cell), BlockPos.getZ(cell)), BlockPos.getY(cell)) ?: return
		if (stand >= 0) offer(index, chunk, stand, sixteenths(cost))
	}

	/** Runs until everything is reached that costs less than [most] blocks. */
	fun run(most: Double = Double.MAX_VALUE) {
		while (row < rows.size && row <= most) {
			val places = rows[row]
			if (places != null) {
				var at = 0
				while (at < places.size) {
					val place = places.getInt(at++)
					val index = place ushr PLACE_BITS
					val stand = place and PLACE_MASK
					val cost = costs[index]!![stand]
					// It was cheaper by another way and had its turn.
					if (cost shr 4 != row) continue
					settled++
					expand(index, stand, cost)
				}
				rows[row] = null
			}
			row++
		}
	}

	/** What the way from [cell] costs at least, infinite where none is known; NaN for a cell that is no place on the map. */
	fun least(cell: Long): Double {
		val index = map.index(BlockPos.getX(cell) shr 4, BlockPos.getZ(cell) shr 4)
		val chunk = (if (index < 0) null else map.chunk(index)) ?: return Double.NaN
		val stand = chunk.find(column(BlockPos.getX(cell), BlockPos.getZ(cell)), BlockPos.getY(cell))
		if (stand < 0) return Double.NaN
		val cost = costs[index]?.get(stand) ?: NONE
		return if (cost == NONE) if (row < rows.size) row.toDouble() else Double.POSITIVE_INFINITY else if (cost shr 4 > row) row.toDouble() else cost / 16.0
	}

	private fun expand(index: Int, stand: Int, cost: Int) {
		val chunk = map.chunk(index)!!
		val column = chunk.column(stand)
		val x = (chunk.chunkX shl 4) + (column and 15)
		val z = (chunk.chunkZ shl 4) + (column shr 4)
		val y = chunk.y(stand)
		val feet = chunk.feet(stand)
		val top = chunk.top(stand)
		val wet = chunk.has(stand, ChunkStands.WET)
		val stair = chunk.has(stand, ChunkStands.STAIR)
		val here = cost + chunk.penalty(stand)
		for (direction in 0 until 8) {
			val dx = WalkCells.DIRECTIONS_X[direction]
			val dz = WalkCells.DIRECTIONS_Z[direction]
			val fx = x - dx
			val fz = z - dz
			val from = if (fx shr 4 == chunk.chunkX && fz shr 4 == chunk.chunkZ) index else map.index(fx shr 4, fz shr 4)
			val other = (if (from < 0) null else map.chunk(from)) ?: continue
			val col = column(fx, fz)
			for (at in other.from(col) until other.from(col + 1)) {
				val fy = other.y(at)
				if (fy < y - 2) continue
				if (fy > y + deepest) break
				if (direction >= 4 && fy != y && (fy > y + 1 || fy < y - 1)) continue
				val high = max(y, fy)
				if (top <= high || other.top(at) <= high) continue
				if (direction >= 4 && !isOpen(x - dx, high, z) && !isOpen(x, high, z - dz)) continue
				val leaves = other.has(at, ChunkStands.WET)
				val rise = feet - other.feet(at)
				if (rise > if (leaves) max(reach, LIFT) else if (stair || other.has(at, ChunkStands.STAIR)) stairReach else reach) continue
				val length = if (direction >= 4) DIAGONAL else 16
				val price = when {
					wet || leaves -> if (dry) continue else max(length, (if (!wet) length + out else (if (direction >= 4) wetDiagonal else wetBlock) + if (leaves) 0 else into))
					rise > step && !stair && !other.has(at, ChunkStands.STAIR) -> length + jump
					rise > LEVEL -> max(length, if (stair) stairUp else stepUp)
					rise < -SLOPE -> length + drops[min(drops.size - 1, -rise / 8)]
					rise < -LEVEL -> length + (-rise * WalkPhysics.STEP_DOWN_TICKS * run).toInt()
					else -> length
				}
				offer(from, other, at, here + price)
			}
		}
		if (climbs.isEmpty()) return
		val ways = climbs.get(BlockPos.asLong(x, y, z)) ?: return
		for (at in ways.indices step 2) {
			val from = ways[at]
			val other = map.index(BlockPos.getX(from) shr 4, BlockPos.getZ(from) shr 4)
			val chunk = (if (other < 0) null else map.chunk(other)) ?: continue
			val place = chunk.find(column(BlockPos.getX(from), BlockPos.getZ(from)), BlockPos.getY(from))
			if (place >= 0) offer(other, chunk, place, here + (ways[at + 1] * climbCost * 16.0).toInt())
		}
	}

	private fun isOpen(x: Int, y: Int, z: Int): Boolean {
		val index = map.index(x shr 4, z shr 4)
		return (if (index < 0) null else map.chunk(index))?.isOpen(column(x, z), y) == true
	}

	private fun offer(index: Int, chunk: ChunkStands, stand: Int, cost: Int) {
		val costs = costs[index] ?: IntArray(chunk.size).also {
			it.fill(NONE)
			this.costs[index] = it
		}
		val before = costs[stand]
		if (cost >= before) return
		costs[stand] = cost
		val row = cost shr 4
		// Cheaper by less than a row: it is in there already.
		if (before != NONE && before shr 4 == row) return
		while (rows.size <= row) rows.add(null)
		(rows[row] ?: IntArrayList().also { rows[row] = it }).add(index shl PLACE_BITS or stand)
	}

	private companion object {
		const val PLACE_BITS = 16
		const val PLACE_MASK = 0xFFFF
		const val NONE = Int.MAX_VALUE
		const val SQRT2 = 1.4142135623730951
		const val DIAGONAL = 22
		/** Floors this close are level, and deeper than this lies no slope (sixteenths). */
		const val LEVEL = 3
		const val SLOPE = 16
		/** The highest bank over feet in the water. */
		const val LIFT = 22

		fun column(x: Int, z: Int): Int = (z and 15 shl 4) or (x and 15)
		fun sixteenths(blocks: Double): Int = (blocks * 16.0).toInt()
	}
}
