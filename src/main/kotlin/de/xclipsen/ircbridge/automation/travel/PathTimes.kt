package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap
import net.minecraft.core.BlockPos
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Walking times over the standable cells of a bounded box (the farm bot's target choice, decision 22 of
 * docs/spot-farming.md): a Dijkstra flood from one feet cell, priced like the planner's walk edges ([RouteSearch]):
 * sprinting ticks per block at [ticksPerBlock], a rise as a walked step-up with the Autostep Talisman ([autostep]) or a
 * jump, a drop of up to [MAX_DROP] blocks at [TravelTiming.DROP_PER_BLOCK] per block; diagonals only where both cells
 * beside them leave room for the body. Cells outside [bounds], no-go columns and unknown cells are never entered.
 *
 * It runs on the planner thread as a path-time request ([TravelPlanner.submitPathTimes]) with its own small budget:
 * at most [maxExpansions] cells per flood and the [deadlineNanos] of the request; a flood that runs out keeps what it
 * reached (farther cells then fall back to the straight line at the caller). Not thread-safe: one per request.
 */
internal class PathTimes(
	private val cells: WarpCells,
	private val bounds: Bounds,
	private val ticksPerBlock: Double,
	private val autostep: Boolean,
	private val noGo: NoGoColumns = NoGoColumns.NONE,
	private val maxExpansions: Int = DEFAULT_MAX_EXPANSIONS,
	private val deadlineNanos: Long = Long.MAX_VALUE,
) {
	/** An inclusive box of feet cells. */
	class Bounds(val minX: Int, val minY: Int, val minZ: Int, val maxX: Int, val maxY: Int, val maxZ: Int) {
		fun contains(x: Int, y: Int, z: Int): Boolean = x in minX..maxX && y in minY..maxY && z in minZ..maxZ
	}

	/** Cells expanded by every flood of this instance. */
	var expanded = 0
		private set

	/** Whether a flood stopped at the expansion cap or the deadline. */
	var truncated = false
		private set

	private var heapCost = DoubleArray(256)
	private var heapCell = LongArray(256)
	private var heapSize = 0

	/** Ticks from [start] (a feet cell) to every cell the flood reached, the start at 0; empty when it is not standable. */
	fun flood(start: Long): Long2DoubleOpenHashMap {
		val best = Long2DoubleOpenHashMap()
		best.defaultReturnValue(Double.NaN)
		if (!standable(BlockPos.getX(start), BlockPos.getY(start), BlockPos.getZ(start))) return best
		heapSize = 0
		best.put(start, 0.0)
		push(0.0, start)
		var count = 0
		while (heapSize > 0) {
			val cost = heapCost[0]
			val cell = pop()
			if (cost > best.get(cell)) continue
			if (++count > maxExpansions || (count and 255 == 0 && System.nanoTime() > deadlineNanos)) {
				truncated = true
				break
			}
			expanded++
			expand(cell, cost, best)
		}
		return best
	}

	private fun expand(cell: Long, cost: Double, best: Long2DoubleOpenHashMap) {
		val x = BlockPos.getX(cell)
		val y = BlockPos.getY(cell)
		val z = BlockPos.getZ(cell)
		for (dx in -1..1) {
			for (dz in -1..1) {
				if (dx == 0 && dz == 0) continue
				val nx = x + dx
				val nz = z + dz
				val diagonal = dx != 0 && dz != 0
				// A diagonal step needs room for the body in both cells it cuts past.
				if (diagonal && !(open(x + dx, y, z) && open(x, y, z + dz))) continue
				val ny = landing(nx, y, nz, x, z) ?: continue
				if (diagonal && ny > y) continue
				val rise = ny - y
				var step = (if (diagonal) SQRT2 else 1.0) * ticksPerBlock
				step += when {
					rise > 0 -> if (autostep) Autostep.STEP_UP_TICKS else TravelTiming.JUMP
					rise < 0 -> -rise * TravelTiming.DROP_PER_BLOCK
					else -> 0.0
				}
				val next = BlockPos.asLong(nx, ny, nz)
				val total = cost + step
				val known = best.get(next)
				if (known.isNaN() || total < known) {
					best.put(next, total)
					push(total, next)
				}
			}
		}
	}

	/** The feet height reached by stepping from (fromX, [y], fromZ) into column ([x], [z]): level, one up, or a drop. */
	private fun landing(x: Int, y: Int, z: Int, fromX: Int, fromZ: Int): Int? {
		if (standable(x, y, z)) return y
		// One up: head room above the start for the jump or step, the cell above standable.
		if (standable(x, y + 1, z) && passable(fromX, y + 2, fromZ)) return y + 1
		// Down: the body falls through the column until it stands, at most MAX_DROP blocks.
		if (!open(x, y, z)) return null
		for (drop in 1..MAX_DROP) {
			val ny = y - drop
			if (standable(x, ny, z)) return ny
			if (!passable(x, ny, z)) return null
		}
		return null
	}

	private fun standable(x: Int, y: Int, z: Int): Boolean = bounds.contains(x, y, z) && TravelRays.isStandable(cells, x, y, z, noGo)

	private fun passable(x: Int, y: Int, z: Int): Boolean {
		val flags = cells.flags(x, y, z)
		return flags and WarpBlocks.UNKNOWN == 0 && flags and WarpBlocks.PASSABLE != 0
	}

	/** Room for the body at feet height [y] in column ([x], [z]). */
	private fun open(x: Int, y: Int, z: Int): Boolean = passable(x, y, z) && passable(x, y + 1, z)

	private fun push(cost: Double, cell: Long) {
		if (heapSize == heapCost.size) {
			heapCost = heapCost.copyOf(heapSize * 2)
			heapCell = heapCell.copyOf(heapSize * 2)
		}
		var i = heapSize++
		while (i > 0) {
			val parent = (i - 1) shr 1
			if (heapCost[parent] <= cost) break
			heapCost[i] = heapCost[parent]
			heapCell[i] = heapCell[parent]
			i = parent
		}
		heapCost[i] = cost
		heapCell[i] = cell
	}

	private fun pop(): Long {
		val top = heapCell[0]
		val lastCost = heapCost[--heapSize]
		val lastCell = heapCell[heapSize]
		var i = 0
		while (true) {
			var child = 2 * i + 1
			if (child >= heapSize) break
			if (child + 1 < heapSize && heapCost[child + 1] < heapCost[child]) child++
			if (heapCost[child] >= lastCost) break
			heapCost[i] = heapCost[child]
			heapCell[i] = heapCell[child]
			i = child
		}
		heapCost[i] = lastCost
		heapCell[i] = lastCell
		return top
	}

	companion object {
		const val DEFAULT_MAX_EXPANSIONS = 6_000
		/** The longest drop a flood steps down (a fall of more than 3 blocks hurts). */
		const val MAX_DROP = 3
		private val SQRT2 = sqrt(2.0)

		/**
		 * The standable feet cell for an entity whose feet are at ([x], [y], [z]): its own cell, or the nearest one at
		 * most [MAX_DROP] below (a jumping or falling mob) or one column aside; null when none.
		 */
		fun feetCell(cells: WarpCells, x: Double, y: Double, z: Double, noGo: NoGoColumns = NoGoColumns.NONE): Long? {
			val bx = floor(x).toInt()
			// Feet half a block up stand in the cell above a bottom slab ([TravelRays.feetY]).
			val by = floor(y + 0.5).toInt()
			val bz = floor(z).toInt()
			for (drop in 0..MAX_DROP) if (TravelRays.isStandable(cells, bx, by - drop, bz, noGo)) return BlockPos.asLong(bx, by - drop, bz)
			for (dx in -1..1) for (dz in -1..1) {
				if (dx == 0 && dz == 0) continue
				for (dy in 0 downTo -1) if (TravelRays.isStandable(cells, bx + dx, by + dy, bz + dz, noGo)) return BlockPos.asLong(bx + dx, by + dy, bz + dz)
			}
			return null
		}
	}
}
