package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.doubles.DoubleArrayList
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayList
import it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue
import it.unimi.dsi.fastutil.longs.LongSet
import it.unimi.dsi.fastutil.longs.LongSets
import net.minecraft.core.BlockPos
import java.util.BitSet
import java.util.PriorityQueue
import kotlin.math.abs

/**
 * Everywhere the feet get to from [start], for [EtherwarpWay]: a step at a time ([grow]), about the nearest first (pure, one thread: the planner's).
 * On foot alone at first, and then over the [leaps] that lead onto ground nobody walks to, and on foot on from there. A body that jumps high
 * finds leaps at every edge: a search that flies all of them takes ten times as long as one without, and nearly all lead where the feet are already.
 * They are looked for where the warp is to go to first ([aim]): what they lead to far off does not see it.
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
				val whole = cost + search.costAt(node)
				open.add(cell)
				costs.add(whole)
				scans.enqueue(rank(open.size - 1))
				found(cell, whole)
			}
		}
	}

	private class Gap(val leap: WalkLeap.Leap, val price: Double, val cost: Double, val shell: Int)

	private val partOf = Long2IntOpenHashMap().apply { defaultReturnValue(-1) }
	/** Dry cells and what the way to them costs, and those not looked at for leaps yet, by their [rank]. */
	private val open = LongArrayList()
	private val costs = DoubleArrayList()
	private val scans = LongHeapPriorityQueue()
	private var gaps = PriorityQueue(FIRST)
	private var aim = start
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
		var flights = 0
		while (flights < STEP_FLIGHTS) {
			val gap = gaps.poll() ?: break
			if (has(gap.leap.to)) continue
			pause()
			flights++
			took(FLIGHT_CELLS)
			if (!leaps.flies(gap.leap)) continue
			// What it leads to is walked over first: of the leaps onto the same ground one is as good as any.
			parts += Part(gap.leap, gap.price, gap.cost)
			return
		}
		if (gaps.isEmpty()) scan(leaps)
	}

	/** Looks for leaps onto new ground from the next cells. */
	private fun scan(leaps: WalkLeap) {
		if (scans.isEmpty) {
			isWhole = true
			return
		}
		val physics = parts[0].search.physics
		var work = 0
		while (work < SCAN_STEP && !scans.isEmpty) {
			pause()
			val cell = open.getLong(scans.dequeueLong().toInt())
			val x = BlockPos.getX(cell)
			val y = BlockPos.getY(cell)
			val z = BlockPos.getZ(cell)
			var edge = false
			for (direction in 0 until 8) {
				// Where the feet walk on nobody leaps.
				val walks = WalkCells.move(cells, x, y, z, direction, scratch, physics) != WalkCells.NONE || direction >= 4 && WalkCells.corner(cells, x, y, z, direction, scratch, physics) != WalkCells.NONE
				if (walks && BlockPos.getY(scratch[0]) >= y - 1) continue
				edge = true
				leaps.over(x, y, z, direction, ::has) { leap, price ->
					val whole = price + WalkCells.extra(cells, BlockPos.getX(leap.to), BlockPos.getY(leap.to), BlockPos.getZ(leap.to), false)
					if (!banned.contains(WalkSearch.edgeKey(leap.from, leap.to))) costOf(leap.from)?.let { gaps += Gap(leap, whole, it + whole, shell(leap.to)) }
				}
			}
			work += if (edge) SCAN_CELLS else 1
		}
		took(work)
	}

	/** From now on leaps are looked for from the places nearest to [cell] first. */
	fun aim(cell: Long) {
		if (cell == aim) return
		aim = cell
		val waiting = IntArray(scans.size()) { scans.dequeueLong().toInt() }
		waiting.forEach { scans.enqueue(rank(it)) }
		gaps = PriorityQueue(FIRST).also { all -> gaps.mapTo(all) { Gap(it.leap, it.price, it.cost, shell(it.leap.to)) } }
	}

	/** How far [cell] is from the [aim], in [SHELL] blocks: within one the cheapest counts. */
	private fun shell(cell: Long): Int =
		maxOf(abs(BlockPos.getX(cell) - BlockPos.getX(aim)), abs(BlockPos.getY(cell) - BlockPos.getY(aim)), abs(BlockPos.getZ(cell) - BlockPos.getZ(aim))) / SHELL

	/** The place in [open] at [index] with what makes it come sooner before it: its shell, and then its cost. */
	private fun rank(index: Int): Long = (shell(open.getLong(index)).toLong() shl 52) or (costs.getDouble(index).toLong().coerceAtMost(MOST_COST) shl 32) or index.toLong()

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
		val FIRST: Comparator<Gap> = compareBy<Gap> { it.shell }.thenBy { it.cost }
		/** Cells of a step on foot, and what one that looks for leaps takes, or for flying them. */
		const val STEP_CELLS = 4_000
		const val SCAN_STEP = 1_000
		const val STEP_FLIGHTS = 50
		/** What it takes to look for the leaps over the edges of a cell, and to fly one, in cells ([WalkSearch] counts the same). */
		const val SCAN_CELLS = 5
		const val FLIGHT_CELLS = 20
		const val SHELL = 8
		const val MOST_COST = 0xFFFFFL
	}
}
