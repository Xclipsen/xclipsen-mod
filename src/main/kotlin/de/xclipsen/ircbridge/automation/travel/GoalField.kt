package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import java.util.BitSet
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What the rest of a way costs at least, for one [WalkSearch] after the other to the same goal: [field] of the goal with climbs and leaps for the time
 * they take (plain) or, where they are [dearer] than that, at their price there, and with leaps or without. Each one is worked out when it is first asked for.
 */
internal class GoalGuide(dearer: Boolean, private val hasLeaps: Boolean, private val field: (plain: Boolean, leaps: Boolean) -> GoalField) {
	private val walking by lazy(LazyThreadSafetyMode.NONE) { field(!dearer, false) }
	private val leaping by lazy(LazyThreadSafetyMode.NONE) { if (hasLeaps) field(!dearer, true) else walking }
	private val plain by lazy(LazyThreadSafetyMode.NONE) { if (!dearer) leaping else field(true, hasLeaps) }

	/** From [cell] without a leap; 0 where nothing is known of it, infinite where no way leads on. */
	fun onFoot(cell: Long): Double = walking.least(cell)

	/** The same with leaps. */
	fun leaping(cell: Long): Double = leaping.least(cell)

	/** With climbs and leaps for the time they take. */
	fun plain(cell: Long): Double = plain.least(cell)
}

/**
 * What the way to the goal costs at least, from every place on the map ([StandMap]) that leads there: a guide for [WalkSearch], which
 * then looks at little more than the way itself, and knows at once when no way leads there at all.
 *
 * Searched backwards from the goal over all moves of [LiquidCells.move], [WalkCells.corner], [WalkClimb] and, with [leaps],
 * [WalkLeap], each one judged only by the heights of the floors and the open air over them, never by what it does not know: it
 * may take a move for possible that is none, but not the other way round, and it never takes one for dearer than the search
 * does. So the search with it finds what it finds without it. What it has not reached is infinitely far away.
 *
 * With a cell to run [towards] it looks that way first (an A* backwards) and leaves out what lies on no short way from there.
 */
internal class GoalField(
	private val map: StandMap,
	private val physics: WalkPhysics,
	water: Water?,
	/** So many times their price climbs and leaps cost; null goes without them. */
	climbs: Double?,
	leaps: Double?,
	private val towards: Long = NOWHERE,
) {
	/** What water costs at least, in blocks of running: a block through it, going in, and coming out. */
	data class Water(val block: Double, val into: Double, val out: Double)

	private val run = physics.runSpeed
	private val dry = water == null
	private val wetBlock = units(max(1.0, water?.block ?: 1.0))
	private val wetDiagonal = units(max(1.0, water?.block ?: 1.0) * SQRT2)
	private val into = units(water?.into ?: 0.0)
	private val out = units(water?.out ?: 0.0)

	private val step = ceil(physics.stepHeight * 16.0).toInt()
	private val reach = max(step, ceil(physics.jumpReach * 16.0).toInt())
	private val stairReach = max(reach, step + 8)
	private val deepest = physics.maxDrop + 1
	/** The search's own prices ([WalkSearch.stepCost]) by [stairs] and rise. */
	private val lowest = -16 * (deepest + 2)
	private val straight = Array(4) { stairs -> prices(1.0, stairs, 0.0) }
	private val diagonal = Array(4) { stairs -> prices(SQRT2, stairs, 0.0) }
	private val corner = Array(4) { stairs -> prices(SQRT2, stairs, WalkSearch.CORNER_COST) }

	private val costs = arrayOfNulls<IntArray>(map.size)
	private val done = arrayOfNulls<BitSet>(map.size)
	/** Places by what a whole way over them costs, a block apart. */
	private val rows = ArrayList<IntArrayList?>()
	private var row = 0
	/** The climbs and leaps, and what one costs in parts of its price. */
	private val links = listOfNotNull(climbs?.let { map.climbs to units(it) }, leaps?.let { map.leaps to units(it) })

	/** Places looked at. */
	var settled = 0
		private set

	/** What a step over [length] blocks costs, and [more], by its rise from [lowest] on; where one of its floors is a stair it may be walked or jumped. */
	private fun prices(length: Double, stairs: Int, more: Double): IntArray = IntArray(stairReach - lowest + 1) {
		val rise = lowest + it
		fun price(kind: Int) = units(WalkSearch.stepCost(length, kind, rise / 16.0, stairs and TO_STAIR != 0, physics) + more)
		when {
			rise < -SLOPE -> price(WalkCells.DROP)
			rise <= step -> price(WalkCells.WALK)
			stairs == 0 -> price(WalkCells.JUMP)
			else -> min(price(WalkCells.WALK), price(WalkCells.JUMP))
		}
	}

	/** The way goes on from [cell] at [cost] (blocks): the goal itself, one that will do instead, or one that leads on into the unknown. False when it is no place on the map. */
	fun begin(cell: Long, cost: Double): Boolean {
		val index = index(BlockPos.getX(cell), BlockPos.getZ(cell))
		val chunk = if (index < 0) null else map.chunk(index)
		val stand = chunk?.find(column(BlockPos.getX(cell), BlockPos.getZ(cell)), BlockPos.getY(cell)) ?: return false
		if (stand >= 0 && cost < Double.POSITIVE_INFINITY) offer(index, chunk, stand, units(cost))
		return stand >= 0
	}

	/** Runs until everything is reached over which a whole way costs less than [most] blocks; [pause] is called over and over and may end it with an exception, it goes on from there. */
	fun run(most: Double = Double.MAX_VALUE, pause: () -> Unit = {}) {
		while (row < rows.size && row <= most) {
			pause()
			val places = rows[row]
			if (places != null) {
				var at = 0
				while (at < places.size) {
					val place = places.getInt(at++)
					val index = StandMap.chunkOf(place)
					val stand = StandMap.standOf(place)
					val done = done[index]!!
					// It was cheaper by another way and had its turn.
					if (done.get(stand)) continue
					done.set(stand)
					settled++
					expand(index, stand, costs[index]!![stand])
				}
				rows[row] = null
			}
			row++
		}
	}

	/** Runs until the way from [cell] is known, and a little further: a real one winds more than this knows. Not past ways of [most] blocks. */
	fun runTo(cell: Long, most: Double = Double.MAX_VALUE, pause: () -> Unit = {}) {
		val index = index(BlockPos.getX(cell), BlockPos.getZ(cell))
		val stand = (if (index < 0) null else map.chunk(index))?.find(column(BlockPos.getX(cell), BlockPos.getZ(cell)), BlockPos.getY(cell)) ?: -1
		// Nobody knows this place: everything is looked at.
		if (stand < 0) return run(most, pause)
		while (row < rows.size && done[index]?.get(stand) != true) if (row > most) return else run(row.toDouble(), pause)
		run(row * BEYOND_START + 32.0, pause)
	}

	/**
	 * All cells a way leads from to where the field begins, when these are few and [start] is not among them: from nowhere else one does. The field
	 * is one without leaps, for this alone: of those that end in here it takes only the ones that a body [flies], as long as that says so. Null where a
	 * way may come from elsewhere.
	 */
	fun pocket(start: Long, pause: () -> Unit, flies: (from: Long, to: Long) -> Boolean?): LongOpenHashSet? {
		val flown = LongOpenHashSet()
		do {
			while (row < rows.size) {
				if (settled >= POCKET) return null
				run(row + POCKET_ROWS, pause)
			}
			if (least(start) < Double.POSITIVE_INFINITY) return null
			var goesOn = false
			val cells = LongOpenHashSet()
			for (index in costs.indices) {
				val costs = costs[index] ?: continue
				val chunk = map.chunk(index)!!
				// A step or a leap, of up to two chunks, may come from one that is not known.
				if ((-2..2).any { dx -> (-2..2).any { dz -> map.index(chunk.chunkX + dx, chunk.chunkZ + dz).let { it < 0 || map.chunk(it) == null } } }) return null
				for (stand in costs.indices) if (costs[stand] != NONE) {
					val to = cell(chunk, stand)
					cells.add(to)
					map.leaps.into(index, stand) { place, _ ->
						val other = StandMap.chunkOf(place)
						val beside = map.chunk(other)!!
						val at = StandMap.standOf(place)
						if (this.costs[other]?.let { it[at] != NONE } == true || !flown.add(place.toLong() shl 32 or StandMap.place(index, stand).toLong())) return@into
						pause()
						if (!(flies(cell(beside, at), to) ?: return null)) return@into
						offer(other, beside, at, 0)
						goesOn = true
					}
				}
			}
			if (!goesOn) return cells
		} while (true)
	}

	private fun cell(chunk: ChunkStands, stand: Int): Long =
		BlockPos.asLong((chunk.chunkX shl 4) + (chunk.column(stand) and 15), chunk.y(stand), (chunk.chunkZ shl 4) + (chunk.column(stand) shr 4))

	/** What the way from [cell] costs at least, infinite where none is known; 0 for a cell that is no place on the map. */
	fun least(cell: Long): Double {
		val index = index(BlockPos.getX(cell), BlockPos.getZ(cell))
		val chunk = (if (index < 0) null else map.chunk(index)) ?: return 0.0
		val stand = chunk.find(column(BlockPos.getX(cell), BlockPos.getZ(cell)), BlockPos.getY(cell))
		if (stand < 0) return 0.0
		if (done[index]?.get(stand) == true) return costs[index]!![stand] / BLOCK.toDouble()
		return if (row < rows.size) max(0.0, row - ahead(BlockPos.getX(cell), BlockPos.getZ(cell)) / BLOCK.toDouble()) else Double.POSITIVE_INFINITY
	}

	/** What the way from [cell] costs at least that goes on with a step into the chunk beside it, [dx] and [dz] chunks further, and not back again; infinite where none is known. */
	fun beyond(cell: Long, dx: Int, dz: Int): Double {
		val x = BlockPos.getX(cell) + dx
		val z = BlockPos.getZ(cell) + dz
		val index = index(x, z)
		val chunk = (if (index < 0) null else map.chunk(index)) ?: return Double.POSITIVE_INFINITY
		val here = least(cell).let { if (it > 0.0) it else Double.POSITIVE_INFINITY }
		var least = Double.POSITIVE_INFINITY
		val from = BlockPos.getY(cell)
		for (stand in chunk.from(column(x, z)) until chunk.from(column(x, z) + 1)) {
			val y = chunk.y(stand)
			// A floor under the next one is none to step onto from here.
			if (y - from !in -deepest..2 || !chunk.fits(stand, max(y, from))) continue
			if (from - y > 1 && dx != 0 && dz != 0 || from - y > WalkPhysics.SHORT_DROP && !isMissHarmless(x, from, z, dx, dz)) continue
			val there = least(BlockPos.asLong(x, y, z))
			if (there < here) least = min(least, there + 1.0)
		}
		return least
	}

	private fun expand(index: Int, stand: Int, cost: Int) {
		val here = cost + map.chunk(index)!!.penalty(stand)
		into(index, stand) { from, chunk, at, price -> offer(from, chunk, at, here + price) }
	}

	/** Every move that ends at place [stand] of chunk [index]: from which place it comes, and its price without what the place itself costs. */
	private inline fun into(index: Int, stand: Int, visit: (index: Int, chunk: ChunkStands, stand: Int, price: Int) -> Unit) {
		val chunk = map.chunk(index)!!
		val column = chunk.column(stand)
		val x = (chunk.chunkX shl 4) + (column and 15)
		val z = (chunk.chunkZ shl 4) + (column shr 4)
		val y = chunk.y(stand)
		val feet = chunk.feet(stand)
		val wet = chunk.has(stand, ChunkStands.WET)
		val stair = if (chunk.has(stand, ChunkStands.STAIR)) TO_STAIR else 0
		for (direction in 0 until 8) {
			val fx = x - WalkCells.DIRECTIONS_X[direction]
			val fz = z - WalkCells.DIRECTIONS_Z[direction]
			val from = if (fx shr 4 == chunk.chunkX && fz shr 4 == chunk.chunkZ) index else index(fx, fz)
			val other = (if (from < 0) null else map.chunk(from)) ?: continue
			val col = column(fx, fz)
			for (at in other.from(col) until other.from(col + 1)) {
				val fy = other.y(at)
				val leaves = other.has(at, ChunkStands.WET)
				// Out of the water a bank may be two blocks up; on land that takes a leap.
				if (fy < y - if (leaves) 2 else 1) continue
				if (fy > y + deepest) break
				val high = max(y, fy)
				if (!chunk.fits(stand, high) || !other.fits(at, high)) continue
				val stairs = if (other.has(at, ChunkStands.STAIR)) stair or FROM_STAIR else stair
				val rise = feet - other.feet(at)
				if (rise > if (leaves) max(reach, LIFT) else if (stairs != 0) stairReach else reach) continue
				if ((wet || leaves) && dry) continue
				if (direction >= 4) {
					if (fy > y + 1 || fy < y - 1 || chunk.top(stand) <= high || other.top(at) <= high) continue
					if (wet != leaves) continue
					// On level ground, or else over the corner between two gaps.
					if (fy == y && isPlace(fx, y, z, wet) && isPlace(x, y, fz, wet)) visit(from, other, at, if (wet) wetDiagonal else diagonal[stairs][rise - lowest])
					else if (!wet && rise >= -SLOPE && isOpen(fx, high, z) && isOpen(x, high, fz)) visit(from, other, at, corner[stairs][rise - lowest])
					continue
				}
				if (fy - y > WalkPhysics.SHORT_DROP && !isMissHarmless(x, fy, z, WalkCells.DIRECTIONS_X[direction], WalkCells.DIRECTIONS_Z[direction])) continue
				visit(from, other, at, if (wet || leaves) max(BLOCK, (if (wet) wetBlock else BLOCK) + if (leaves == wet) 0 else if (wet) into else out) else straight[stairs][rise - lowest])
			}
		}
		for ((links, times) in links) links.into(index, stand) { from, price ->
			visit(StandMap.chunkOf(from), map.chunk(StandMap.chunkOf(from))!!, StandMap.standOf(from), price * times shr UNIT_BITS)
		}
	}

	/** [WalkCells.missHarmless] by the open air on the map; what lies outside of it is taken for harmless. */
	private fun isMissHarmless(x: Int, y: Int, z: Int, dx: Int, dz: Int): Boolean {
		for (side in -1..1) for (ahead in (if (side == 0) 1 else 0)..WalkCells.MISS_AHEAD) {
			val cx = x + dx * ahead + dz * side
			val cz = z + dz * ahead + dx * side
			val index = index(cx, cz)
			val fall = (if (index < 0) null else map.chunk(index))?.fall(column(cx, cz), y) ?: 0
			if (fall > deepest) return false
			if (fall == 0) break
		}
		return true
	}

	/** What the field takes the move from cell [from] to cell [to] to cost at least, what [to] itself costs included; infinite where it knows of none (tests). */
	fun price(from: Long, to: Long): Double {
		val index = index(BlockPos.getX(to), BlockPos.getZ(to))
		val stand = (if (index < 0) null else map.chunk(index))?.find(column(BlockPos.getX(to), BlockPos.getZ(to)), BlockPos.getY(to)) ?: -1
		if (stand < 0) return Double.POSITIVE_INFINITY
		var least = NONE
		into(index, stand) { _, chunk, at, price ->
			val column = chunk.column(at)
			if (BlockPos.asLong((chunk.chunkX shl 4) + (column and 15), chunk.y(at), (chunk.chunkZ shl 4) + (column shr 4)) == from) least = min(least, price)
		}
		return if (least == NONE) Double.POSITIVE_INFINITY else (least + map.chunk(index)!!.penalty(stand)) / BLOCK.toDouble()
	}

	/** There is a place in cell ([x], [y], [z]), in water or not. */
	private fun isPlace(x: Int, y: Int, z: Int, wet: Boolean): Boolean {
		val index = index(x, z)
		val chunk = (if (index < 0) null else map.chunk(index)) ?: return false
		val stand = chunk.find(column(x, z), y)
		return stand >= 0 && chunk.has(stand, ChunkStands.WET) == wet
	}

	private fun isOpen(x: Int, y: Int, z: Int): Boolean {
		val index = index(x, z)
		return (if (index < 0) null else map.chunk(index))?.isOpen(column(x, z), y) == true
	}

	/** What the way on from there to where the field runs [towards] costs at least. */
	private fun ahead(x: Int, z: Int): Int {
		if (towards == NOWHERE) return 0
		val dx = (x - BlockPos.getX(towards)).toDouble()
		val dz = (z - BlockPos.getZ(towards)).toDouble()
		// Asked for at every place: `hypot` alone took more than half of the time of a field.
		return units(sqrt(dx * dx + dz * dz))
	}

	private fun index(x: Int, z: Int): Int = map.index(x shr 4, z shr 4)

	private fun column(x: Int, z: Int): Int = StandMap.column(x, z)

	private fun offer(index: Int, chunk: ChunkStands, stand: Int, cost: Int) {
		val costs = costs[index] ?: IntArray(chunk.size).also {
			it.fill(NONE)
			this.costs[index] = it
			done[index] = BitSet(chunk.size)
		}
		val before = costs[stand]
		if (cost >= before) return
		costs[stand] = cost
		val column = chunk.column(stand)
		val ahead = ahead((chunk.chunkX shl 4) + (column and 15), (chunk.chunkZ shl 4) + (column shr 4))
		val row = max(row, cost + ahead shr UNIT_BITS)
		val done = done[index]!!
		// It had its turn too soon: within a row they come in any order.
		if (done.get(stand)) done.clear(stand)
		// Cheaper by less than a row: it is in there already.
		else if (before != NONE && max(this.row, before + ahead shr UNIT_BITS) == row) return
		while (rows.size <= row) rows.add(null)
		(rows[row] ?: IntArrayList().also { rows[row] = it }).add(StandMap.place(index, stand))
	}

	companion object {
		private const val NONE = Int.MAX_VALUE
		private const val NOWHERE = Long.MIN_VALUE
		private const val SQRT2 = 1.4142135623730951
		/** Costs are counted in these parts of a block. */
		private const val UNIT_BITS = 8
		private const val BLOCK = 1 shl UNIT_BITS
		/** Which end of a step is a stair. */
		private const val TO_STAIR = 1
		private const val FROM_STAIR = 2
		/** So many times as far as to the start: beyond it the search seldom looks. */
		private const val BEYOND_START = 1.1
		/** A [pocket] has fewer places than this, and grows by so many blocks at a time. */
		private const val POCKET = 20_000
		private const val POCKET_ROWS = 8.0
		/** Deeper than this lies no slope (sixteenths). */
		private const val SLOPE = 16
		/** The highest bank over feet in the water: those that stand in it are lifted from its bottom. */
		private const val LIFT = 29
		/** [blocks] of way as costs are counted here. */
		fun units(blocks: Double): Int = (blocks * BLOCK).toInt()
	}
}
