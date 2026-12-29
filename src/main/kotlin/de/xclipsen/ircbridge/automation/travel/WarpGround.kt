package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongSet
import it.unimi.dsi.fastutil.longs.LongSets
import net.minecraft.core.BlockPos
import java.util.BitSet
import java.util.PriorityQueue

/**
 * Everywhere the feet get to from [start], for [EtherwarpWay]: a step at a time ([grow]), about the nearest first (pure, one thread: the planner's).
 * On foot alone at first, and then over the [leaps] that lead onto ground nobody walks to, and on foot on from there. A body that jumps high
 * finds leaps at every edge: a search that flies all of them takes ten times as long as one without, and nearly all lead where the feet are already.
 */
internal class WarpGround(
	private val cells: WarpCells,
	private val start: Long,
	/** A search on foot, without a goal, over all the feet get to but for what is [known]. */
	private val walk: (from: Long, known: (cell: Long) -> Boolean) -> WalkSearch,
	/** Runs a search until it has come far enough; it may go on from there. */
	private val run: (search: WalkSearch, isEnough: (WalkSearch) -> Boolean) -> Unit,
	private val leaps: WalkLeap? = null,
	/** Leaps ([WalkSearch.edgeKey]) that did not work. */
	private val banned: LongSet = LongSets.EMPTY_SET,
	/** Called over and over; it may end the search with an exception. */
	private val pause: () -> Unit = {},
	/** What looking for leaps took, in cells of a search. */
	private val took: (cells: Int) -> Unit = {},
) {
	/** Ground the feet walk over, reached by [leap] from another part; [cost]: what the way to its first cell costs. */
	private inner class Part(val leap: WalkLeap.Leap?, val price: Double, val cost: Double) {
		private val index = parts.size
		val search: WalkSearch = walk(leap?.to ?: start) { cell -> partOf.get(cell).let { it >= 0 && it != index } }
		/** Nodes of the search that are in [partOf]. */
		private val taken = BitSet()

		/** Takes over what the search came to since. */
		fun take(found: (cell: Long, cost: Double) -> Unit) {
			for (node in 0 until search.nodeCount) {
				if (!search.isClosed(node) || taken.get(node)) continue
				taken.set(node)
				val cell = search.cellAt(node)
				partOf.put(cell, index)
				if (LiquidCells.wet(cells, cell)) continue
				open.add(cell)
				found(cell, cost + search.costAt(node))
			}
		}
	}

	private class Gap(val leap: WalkLeap.Leap, val price: Double, val cost: Double)

	private val partOf = Long2IntOpenHashMap().apply { defaultReturnValue(-1) }
	/** Dry cells, from [scanned] on not looked at for leaps yet. */
	private val open = LongArrayList()
	private var scanned = 0
	private val gaps = PriorityQueue(compareBy<Gap> { it.cost })
	private val parts = ArrayList<Part>()
	private val scratch = LongArray(1)

	init {
		parts += Part(null, 0.0, 0.0)
	}

	/** Every place the feet get to is known. */
	var isWhole = false
		private set

	/** And every one they get to without a leap. */
	val isWalked: Boolean get() = parts[0].search.status != WalkSearch.Status.RUNNING

	/** The feet get to no place without a leap that costs less and is not known. */
	val reached: Double get() = parts[0].search.reached

	/** Goes on for a step; [found] sees every dry cell it comes to, with what the way there costs. */
	fun grow(found: (cell: Long, cost: Double) -> Unit) {
		val part = parts.last()
		val search = part.search
		if (search.status == WalkSearch.Status.RUNNING) {
			val before = search.settled
			run(search) { it.settled >= before + STEP_CELLS }
			part.take(found)
			return
		}
		if (leaps == null) {
			isWhole = true
			return
		}
		if (scanned < open.size) return scan(leaps)
		// Of the leaps onto new ground the first one that is flown is as good as any: what it leads to is walked over then.
		var flights = 0
		while (flights < STEP_FLIGHTS) {
			val gap = gaps.poll()
			if (gap == null) {
				isWhole = true
				return
			}
			if (has(gap.leap.to)) continue
			pause()
			flights++
			took(FLIGHT_CELLS)
			if (!leaps.flies(gap.leap)) continue
			parts += Part(gap.leap, gap.price, gap.cost)
			return
		}
	}

	/** Looks for leaps onto new ground from the next cells. */
	private fun scan(leaps: WalkLeap) {
		val first = scanned
		val until = minOf(open.size, first + STEP_CELLS)
		val physics = parts[0].search.physics
		while (scanned < until) {
			if (scanned and 63 == 0) pause()
			val cell = open.getLong(scanned++)
			val x = BlockPos.getX(cell)
			val y = BlockPos.getY(cell)
			val z = BlockPos.getZ(cell)
			for (direction in 0 until 8) {
				// Where the feet walk on nobody leaps.
				val walks = WalkCells.move(cells, x, y, z, direction, scratch, physics) != WalkCells.NONE || direction >= 4 && WalkCells.corner(cells, x, y, z, direction, scratch, physics) != WalkCells.NONE
				if (walks && BlockPos.getY(scratch[0]) >= y - 1) continue
				leaps.over(x, y, z, direction, ::has) { leap, price ->
					val whole = price + WalkCells.extra(cells, BlockPos.getX(leap.to), BlockPos.getY(leap.to), BlockPos.getZ(leap.to), false)
					if (!banned.contains(WalkSearch.edgeKey(leap.from, leap.to))) costOf(leap.from)?.let { gaps += Gap(leap, whole, it + whole) }
				}
			}
		}
		took(scanned - first)
	}

	fun has(cell: Long): Boolean = partOf.containsKey(cell)

	private fun costOf(cell: Long): Double? = partOf.get(cell).let { if (it < 0) null else parts[it].cost + parts[it].search.costOf(cell) }

	/** The way from [start] to a cell it [has]. */
	fun pathTo(cell: Long): WalkPath.Raw? {
		val part = parts.getOrNull(partOf.get(cell)) ?: return null
		val own = part.search.pathTo(cell) ?: return null
		val leap = part.leap ?: return own
		val before = pathTo(leap.from) ?: return null
		val kinds = own.kinds.clone().also { it[0] = WalkLeap.LEAP.toByte() }
		return WalkPath.Raw(before.cells + own.cells, before.kinds + kinds, before.cost + part.price + own.cost, own.stepHeight)
	}

	/** Where a way ends that leads to [cell] ([WalkSearch.over]). */
	fun over(cell: Long): Long = parts[0].search.over(cell)

	private companion object {
		/** Cells of a step, walked over or looked at for leaps. */
		const val STEP_CELLS = 4_000
		const val STEP_FLIGHTS = 50
		/** What it takes to fly a leap, in cells. */
		const val FLIGHT_CELLS = 20
	}
}
