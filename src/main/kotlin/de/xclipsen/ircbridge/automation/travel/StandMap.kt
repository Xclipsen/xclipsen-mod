package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongArrayList
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * Where the searches of one plan have their [StandMap] from: [work] is what is still to be looked up for it, in cells a search gets through
 * meanwhile, unless others are at it already ([comes]). [island] is what is remembered of the whole island ([IslandMap]).
 */
internal class StandSource(val island: IslandMap? = null, private val comes: () -> Boolean = { false }, private val work: () -> Int = { 0 }, make: () -> StandMap) {
	private val made = lazy(LazyThreadSafetyMode.NONE, make)
	val map: StandMap by made

	/** An earlier search of the plan needed it: the next one will as well. */
	val isMade: Boolean get() = made.isInitialized()

	fun work(): Int = if (isMade) 0 else if (comes()) NEVER else work.invoke()

	companion object {
		/** Much more than a search looks at. */
		const val NEVER = Int.MAX_VALUE / 8
	}
}

/**
 * The [ChunkStands] of a part of the world [cells], by chunk, with the climbs and leaps of a body between them: all a [GoalField] is
 * made of. A place is a number of its chunk and its own in there ([place]). [keep] hands out the climbs and leaps of a chunk that
 * an earlier map found; the others are looked for in [near], if there is one: that is quicker. One thread.
 */
internal class StandMap(
	private val cells: WarpCells,
	private val physics: WalkPhysics,
	private val fromX: Int,
	private val fromZ: Int,
	private val width: Int,
	private val chunks: Array<ChunkStands?>,
	private val near: NearCells? = null,
	/** Of what is only remembered: the climbs that begin in a chunk ([laddersFrom]). Then there are no others, and no leaps. */
	private val ladders: ((ChunkStands) -> LongArray)? = null,
	/** What the body goes along ladders with: the price of its climbs, and whether it takes those only a warp gets into. */
	private val warps: ClimbWarps.Gear? = null,
	private val keep: (index: Int, make: () -> ChunkMoves) -> ChunkMoves = { _, make -> make() },
) {
	/** The climbs and leaps that begin in one chunk, those by the edge they leave from; each a number ([pack]), a climb with its kind ([BESIDE], [BY_WARP]) for its price. */
	class ChunkMoves(val climbs: LongArray, val leaps: LongArray)

	/** At most so many ([size]) moves that are no step, by where they end: from which place, at what price ([GoalField.units]). */
	class Links(chunks: Int, val size: Int) {
		private val heads = arrayOfNulls<IntArray>(chunks)
		private val next = IntArray(size)
		private val from = IntArray(size)
		private val prices = IntArray(size)
		private var count = 0

		fun add(from: Int, to: Int, places: Int, price: Int) {
			val heads = heads[chunkOf(to)] ?: IntArray(places) { -1 }.also { heads[chunkOf(to)] = it }
			next[count] = heads[standOf(to)]
			this.from[count] = from
			prices[count] = price
			heads[standOf(to)] = count++
		}

		inline fun into(chunk: Int, stand: Int, visit: (from: Int, price: Int) -> Unit) {
			var at = first(chunk, stand)
			while (at >= 0) {
				visit(fromOf(at), priceOf(at))
				at = nextOf(at)
			}
		}

		fun first(chunk: Int, stand: Int): Int = heads[chunk]?.get(stand) ?: -1

		fun nextOf(link: Int): Int = next[link]

		fun fromOf(link: Int): Int = from[link]

		fun priceOf(link: Int): Int = prices[link]
	}

	/** The climbs of the body ([WalkClimb]). */
	val climbs: Links by lazy(LazyThreadSafetyMode.NONE) {
		ladders?.let(::remembered) ?: links(ChunkMoves::climbs) { from, to, kind -> if (kind and BY_WARP != 0 && warps == null) NOT_FOR_IT else priceOf(from, to, kind and BESIDE != 0) }
	}

	private fun priceOf(from: Int, to: Int, endsBeside: Boolean): Int =
		GoalField.units(WalkClimb.ticks(chunks[chunkOf(from)]!!.y(standOf(from)), chunks[chunkOf(to)]!!.y(standOf(to)), endsBeside, warps) * physics.runSpeed)

	/**
	 * The leaps of the body, as [WalkLeap.over] finds them and where [WalkLeap] takes a miss for safe, by the floors and the open air
	 * alone: some of them it does not fly.
	 */
	val leaps: Links by lazy(LazyThreadSafetyMode.NONE) { if (ladders != null) Links(size, 0) else links(ChunkMoves::leaps) { _, _, price -> price } }

	private val step = LongArray(1)
	private val beside: WarpCells get() = near ?: cells
	private val climbing by lazy(LazyThreadSafetyMode.NONE) { WalkClimb(beside, physics, ClimbWarps.Gear(WalkClimb.ANY_RANGE, 0.0, 0)) }
	private val climbingAnybody by lazy(LazyThreadSafetyMode.NONE) { WalkClimb(beside) }
	private val straight by lazy(LazyThreadSafetyMode.NONE) { LeapTable(physics, 1.0) }
	private val diagonal by lazy(LazyThreadSafetyMode.NONE) { LeapTable(physics, SQRT2) }

	val size: Int get() = chunks.size

	fun chunk(index: Int): ChunkStands? = chunks[index]

	fun index(chunkX: Int, chunkZ: Int): Int {
		val column = chunkX - fromX
		val row = chunkZ - fromZ
		return if (column in 0 until width && row >= 0 && row * width + column < chunks.size) row * width + column else -1
	}

	private fun indexAt(x: Int, z: Int): Int = index(x shr 4, z shr 4)

	private fun chunkAt(x: Int, z: Int): ChunkStands? = indexAt(x, z).let { if (it < 0) null else chunks[it] }

	/** The dry place in cell ([x], [y], [z]), or -1. */
	private fun find(x: Int, y: Int, z: Int): Int {
		val index = indexAt(x, z)
		val chunk = (if (index < 0) null else chunks[index]) ?: return -1
		val stand = chunk.find(column(x, z), y)
		return if (stand < 0 || chunk.has(stand, ChunkStands.WET)) -1 else place(index, stand)
	}

	private fun feet(place: Int): Int = chunks[chunkOf(place)]!!.feet(standOf(place))

	/** Looks through the chunk at [index] for climbs and leaps now, not when a field needs them. */
	fun find(index: Int) {
		moves(index)
	}

	/** Every place within [reach] blocks of [cell] in each direction. */
	inline fun forEachNear(cell: Long, reach: Int, visit: (cell: Long) -> Unit) {
		for (x in BlockPos.getX(cell) - reach..BlockPos.getX(cell) + reach) for (z in BlockPos.getZ(cell) - reach..BlockPos.getZ(cell) + reach) {
			val index = index(x shr 4, z shr 4)
			val chunk = (if (index < 0) null else chunk(index)) ?: continue
			for (stand in chunk.from(column(x, z)) until chunk.from(column(x, z) + 1)) {
				if (abs(chunk.y(stand) - BlockPos.getY(cell)) <= reach) visit(BlockPos.asLong(x, chunk.y(stand), z))
			}
		}
	}

	/** Every place at the border of a chunk (`ChunkPos.pack`) that is not known ([isUnknown]). */
	inline fun forEachBorder(visit: (cell: Long, chunk: Long) -> Unit) {
		for (index in 0 until size) {
			val chunk = chunk(index) ?: continue
			for (dx in -1..1) for (dz in -1..1) {
				val beside = if (dx == 0 && dz == 0) index else index(chunk.chunkX + dx, chunk.chunkZ + dz)
				if (beside >= 0 && chunk(beside) != null) continue
				for (x in if (dx < 0) 0..0 else if (dx > 0) 15..15 else 0..15) for (z in if (dz < 0) 0..0 else if (dz > 0) 15..15 else 0..15) {
					for (stand in chunk.from(column(x, z)) until chunk.from(column(x, z) + 1)) {
						val cx = (chunk.chunkX shl 4) + x
						val cz = (chunk.chunkZ shl 4) + z
						if (isUnknown(cx + dx, chunk.y(stand), cz + dz)) visit(BlockPos.asLong(cx, chunk.y(stand), cz), ChunkPos.pack(chunk.chunkX + dx, chunk.chunkZ + dz))
					}
				}
			}
		}
	}

	fun isUnknown(x: Int, y: Int, z: Int): Boolean = WalkSearch.isUnknown(cells, x, y, z)

	private inline fun links(which: (ChunkMoves) -> LongArray, price: (from: Int, to: Int, price: Int) -> Int): Links {
		val links = Links(size, chunks.indices.sumOf { index -> moves(index)?.let { which(it).size } ?: 0 })
		for (index in chunks.indices) for (move in which(moves(index) ?: continue)) {
			val from = place(index + beside((move ushr 43).toInt() and 31), (move ushr 48).toInt())
			val to = place(index + beside((move ushr 22).toInt() and 31), (move ushr 27).toInt() and 0xFFFF)
			val costs = price(from, to, move.toInt() and MOST_PRICE)
			if (costs != NOT_FOR_IT) links.add(from, to, chunks[chunkOf(to)]!!.size, costs)
		}
		return links
	}

	private fun remembered(ladders: (ChunkStands) -> LongArray): Links {
		val known = chunks.map { it?.let(ladders) ?: LongArray(0) }
		val links = Links(size, known.sumOf { it.size / 2 })
		for (cells in known) for (at in cells.indices step 2) {
			val from = find(BlockPos.getX(cells[at]), BlockPos.getY(cells[at]), BlockPos.getZ(cells[at]))
			val to = find(BlockPos.getX(cells[at + 1]), BlockPos.getY(cells[at + 1]), BlockPos.getZ(cells[at + 1]))
			if (from >= 0 && to >= 0) links.add(from, to, chunks[chunkOf(to)]!!.size, priceOf(from, to, endsBeside = false))
		}
		return links
	}

	/** The climbs that any body finds in the chunk at [index]: the cells they lead from and to, one after the other. */
	fun laddersFrom(index: Int): LongArray {
		val ladders = LongArrayList()
		chunks[index]?.forEach(ChunkStands.CLIMB) { x, y, z, _ ->
			climbingAnybody.from(x, y, z) { climb, _ ->
				ladders.add(climb.from)
				ladders.add(climb.to)
			}
		}
		return ladders.toLongArray()
	}

	private val found = arrayOfNulls<ChunkMoves>(chunks.size)

	private fun moves(index: Int): ChunkMoves? = chunks[index]?.let { chunk -> found[index] ?: keep(index) { movesFrom(index, chunk) }.also { found[index] = it } }

	/** How much further the chunk is that [pack] calls [number]. */
	private fun beside(number: Int): Int = number % 5 - 2 + (number / 5 - 2) * width

	/** A move from place [from] to [to], both at most two chunks away from chunk [index], as one number. */
	private fun pack(index: Int, from: Int, to: Int, price: Int): Long =
		standOf(from).toLong() shl 48 or (number(index, chunkOf(from)) shl 43) or (standOf(to).toLong() shl 27) or (number(index, chunkOf(to)) shl 22) or minOf(price, MOST_PRICE).toLong()

	private fun number(index: Int, other: Int): Long = (other % width - index % width + 2 + (other / width - index / width + 2) * 5).toLong()

	private fun movesFrom(index: Int, chunk: ChunkStands): ChunkMoves {
		near?.moveTo(chunk.chunkX, chunk.chunkZ)
		val climbs = LongArrayList()
		chunk.forEach(ChunkStands.CLIMB) { x, y, z, stand ->
			climbing.from(x, y, z) { climb, _ ->
				val to = find(BlockPos.getX(climb.to), BlockPos.getY(climb.to), BlockPos.getZ(climb.to))
				if (to >= 0) climbs.add(pack(index, place(index, stand), to, (if (climb.endsBeside) BESIDE else 0) or if (climb.isByWarp) BY_WARP else 0))
			}
		}
		val leaps = LongArrayList()
		for (stand in 0 until chunk.size) if (!chunk.has(stand, ChunkStands.WET)) for (direction in 0 until 8) leapsFrom(leaps, index, chunk, stand, direction)
		return ChunkMoves(climbs.toLongArray(), leaps.toLongArray())
	}

	/** Leaps off the edge [stand] towards [direction]. */
	private fun leapsFrom(leaps: LongArrayList, index: Int, chunk: ChunkStands, stand: Int, direction: Int) {
		val column = chunk.column(stand)
		val x = (chunk.chunkX shl 4) + (column and 15)
		val y = chunk.y(stand)
		val z = (chunk.chunkZ shl 4) + (column shr 4)
		val feet = chunk.feet(stand)
		if (walksOn(x, y, z, feet, direction)) return
		val table = if (direction < 4) straight else diagonal
		val dx = WalkCells.DIRECTIONS_X[direction]
		val dz = WalkCells.DIRECTIONS_Z[direction]
		var last = table.furthest
		var ahead = 0
		safeUpTo.fill(0)
		while (++ahead <= last) {
			val tx = x + dx * ahead
			val tz = z + dz * ahead
			val other = indexAt(tx, tz)
			val landings = (if (other < 0) null else chunks[other]) ?: return
			val col = column(tx, tz)
			for (at in landings.from(col + 1) - 1 downTo landings.from(col)) {
				val ty = landings.y(at)
				if (ty > y + table.highest) continue
				val rise = landings.feet(at) - feet
				if (ty < y - WalkLeap.LANDING_DEPTH || rise < table.lowest) break
				if (rise > table.highest * 16 || ahead == 1 && rise < LEAST_RISE || landings.has(at, ChunkStands.WET)) continue
				val leap = table.at(ahead, rise)
				if (leap < 0) continue
				// Beyond a floor as high as the edge the way goes on from there, unless [WalkLeap] does not count that one.
				if (ty >= y && landings.isClear(col, ty, y + table.highest + 1)) last = minOf(last, ahead + 1)
				var start = place(index, stand)
				for (back in 1..(leap and 3)) if (start >= 0) start = if (direction < 4 || runsOver(x - dx * back, y, z - dz * back, dx, dz)) find(x - dx * back, y, z - dz * back) else -1
				if (start < 0 || !isSafe(x, y, z, dx, dz, ahead, ty, table.depth)) continue
				leaps.add(pack(index, start, place(other, at), leap shr 2))
			}
			if (!landings.hasRoom(col, y, feet + table.jump shr 4) || ahead == 1 && !landings.isFloored(col, y, y - WalkLeap.MISS_DEPTH)) return
		}
	}

	/** A diagonal step from cell ([x], [y], [z]) towards ([dx], [dz]) stays about level, and so do the cells beside it. */
	private fun runsOver(x: Int, y: Int, z: Int, dx: Int, dz: Int): Boolean {
		val from = find(x, y, z)
		return from >= 0 && isLevel(x + dx, y, z, feet(from), LEVEL) && isLevel(x, y, z + dz, feet(from), LEVEL) && isLevel(x + dx, y, z + dz, feet(from), LEVEL)
	}

	/** From the edge ([x], [y], [z]) with its feet at height [edge] a step leads on in [direction], no deeper than a block: there [WalkSearch] looks for no leap. */
	private fun walksOn(x: Int, y: Int, z: Int, edge: Int, direction: Int): Boolean {
		val tx = x + WalkCells.DIRECTIONS_X[direction]
		val tz = z + WalkCells.DIRECTIONS_Z[direction]
		// Mostly it is level, and that is quickly told. What has no floor there leads nowhere.
		if (if (direction < 4) isLevel(tx, y, tz, edge) else isLevel(tx, y, tz, edge) && isLevel(tx, y, z, edge) && isLevel(x, y, tz, edge)) return true
		if (find(tx, y, tz) < 0 && find(tx, y - 1, tz) < 0 && find(tx, y + 1, tz) < 0) return false
		var kind = WalkCells.move(beside, x, y, z, direction, step, physics)
		if (kind == WalkCells.NONE && direction >= 4) kind = WalkCells.corner(beside, x, y, z, direction, step, physics)
		return kind != WalkCells.NONE && BlockPos.getY(step[0]) >= y - 1
	}

	/** A dry place in cell ([x], [y], [z]) with its floor within [by] sixteenths of a block of [edge]. */
	private fun isLevel(x: Int, y: Int, z: Int, edge: Int, by: Int = 8): Boolean = find(x, y, z).let { it >= 0 && feet(it) - edge in -by..by }

	/** By how much higher than its edge a leap flies: up to so many cells from there [isSafe], -1 - these where it is not any further. */
	private var safeUpTo = IntArray(8)

	/**
	 * Under a leap over [length] cells from the edge ([x], [y], [z]) to height [to], and beside it, is a floor everywhere, at most [depth] deep, that does
	 * no harm. All leaps off an edge in one direction fly over the same cells: [safeUpTo] knows them.
	 */
	private fun isSafe(x: Int, y: Int, z: Int, dx: Int, dz: Int, length: Int, to: Int, depth: Int): Boolean {
		val high = max(y, to)
		if (high - y >= safeUpTo.size) safeUpTo = safeUpTo.copyOf(high - y + 1)
		val last = length + if (length > 1) 1 else 0
		while (safeUpTo[high - y] in 0 until last) {
			val ahead = safeUpTo[high - y] + 1
			for (side in -1..1) {
				val cx = x + dx * ahead + if (dx == 0 || dz != 0) side else 0
				val cz = z + dz * ahead + if (dx != 0 && dz == 0) side else 0
				if (chunkAt(cx, cz)?.isFloored(column(cx, cz), high, y - depth) != true) {
					safeUpTo[high - y] = -ahead
					return false
				}
			}
			safeUpTo[high - y] = ahead
		}
		// -1 - (ahead - 1): the last safe one is the cell before.
		return safeUpTo[high - y].let { if (it < 0) -1 - it >= last else true }
	}

	/** [LeapRules] in numbers, for leaps over cells of [stride] blocks: rises in sixteenths of a block. */
	private class LeapTable(physics: WalkPhysics, stride: Double, rules: LeapRules = LeapRules(physics)) {
		val depth = rules.missDepth
		/** Blocks. */
		val highest = ceil(physics.jumpReach).toInt()
		/** Sixteenths, no less than the feet get up. */
		val jump = ceil(physics.jumpHeight * 16.0).toInt() + 1
		val lowest = max(ceil(rules.lowestRise * 16.0).toInt(), -16 * (WalkLeap.LANDING_DEPTH + 1))
		val furthest = minOf(rules.furthest(stride), MOST_AHEAD)
		private val rises = highest * 16 - lowest + 1
		private val leaps = IntArray((furthest + 1) * rises) {
			val ahead = it / rises
			val rise = (lowest + it % rises) / 16.0
			val run = if (ahead == 0 || rise > physics.jumpReach) -1 else rules.runUp(ahead * stride, rise)
			if (run < 0) -1 else GoalField.units(rules.price(rules.ticks(run, ahead, rise), (run + ahead) * stride)) shl 2 or run
		}

		/** Run-up in the lowest two bits, the price over it; -1 for no leap. */
		fun at(ahead: Int, rise: Int): Int = leaps[ahead * rises + rise - lowest]
	}

	companion object {
		private const val PLACE_BITS = 16
		private const val MOST_PRICE = (1 shl 22) - 1
		/** The body has not what it takes to go there. */
		private const val NOT_FOR_IT = -1
		/** Of a climb: it ends beside its column; only a warp gets into that. */
		private const val BESIDE = 1
		private const val BY_WARP = 2
		/** No leap goes further than two chunks: [pack] knows no others. */
		private const val MOST_AHEAD = 32
		private const val SQRT2 = 1.4142135623730951
		/** At least what [WalkCells.move] still takes for level (sixteenths). */
		private const val LEVEL = 11
		private val LEAST_RISE = ceil(WalkLeap.MIN_RISE * 16.0).toInt()

		fun column(x: Int, z: Int): Int = (z and 15 shl 4) or (x and 15)

		fun place(chunk: Int, stand: Int): Int = chunk shl PLACE_BITS or stand

		fun chunkOf(place: Int): Int = place ushr PLACE_BITS

		fun standOf(place: Int): Int = place and (1 shl PLACE_BITS) - 1
	}
}
