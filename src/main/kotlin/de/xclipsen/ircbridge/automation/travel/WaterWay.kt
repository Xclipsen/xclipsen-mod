package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos

/**
 * What water costs the ways of one plan (pure, one thread). On foot that is the time a body needs through it ([LiquidPhysics]).
 * With an Aspect in the hotbar a warp may lead over it, which only a finished way can tell: so the first search takes water for
 * land at the price of a warp ([LiquidPhysics.WARP_TICKS]), [again] then looks for that warp along the way found, and where there
 * is none the search runs again with the real price. After [TRIES] of them all water has it.
 */
internal class WaterWay(private val water: LiquidPhysics, private val warps: Warps? = null) {
	/** What the walk warps with, and the targets no warp goes to: as [HopScan.step] has them. */
	class Warps(val gear: WarpGear, val pace: HopScan.Pace, val skip: (Long) -> Boolean = { false })

	/** Most of a way on foot is not walked: warps go past it. */
	val warping: Boolean get() = warps != null

	/** What water costs a run of [run] blocks a tick at least in the search with the prices as they are now, for [GoalField]. */
	fun least(run: Double): GoalField.Water = when {
		tries >= TRIES -> GoalField.Water(run / maxOf(water.wade, water.float, water.swim), 0.0, LiquidPhysics.OUT_TICKS * run)
		swum.isEmpty() -> GoalField.Water(1.0, LiquidPhysics.WARP_TICKS * run, 0.0)
		else -> GoalField.Water(1.0, 0.0, 0.0)
	}

	private val swum = LongOpenHashSet()
	private var tries = if (warps == null) TRIES else 0

	/**
	 * What a move over [length] blocks takes longer than its length on land, in ticks: from the ground or from water ([wet], after
	 * [before] blocks of it) into the water of cell [to] of [kind], or out of the water onto it; [ticksPerBlock] on land.
	 */
	fun ticks(cells: WarpCells, wet: Boolean, before: Double, to: Long, kind: Int, length: Double, ticksPerBlock: Double): Double {
		val intoWater = kind == LiquidCells.WADE || kind == LiquidCells.FLOAT
		if (tries < TRIES && !swum.contains(to)) return if (intoWater && !wet) LiquidPhysics.WARP_TICKS else 0.0
		if (!intoWater) return LiquidPhysics.OUT_TICKS
		return water.ticks(kind, length, before, LiquidCells.flows(cells, to)) - length * ticksPerBlock
	}

	/** What the water takes longer than land from each cell of [path] to its end, in blocks of running ([ticksPerBlock]); null for a dry way. */
	fun extra(cells: WarpCells, path: WalkPath, ticksPerBlock: Double): DoubleArray? {
		val size = path.cells.size
		if ((1 until size).none { path.kinds[it].toInt() == LiquidCells.SWIM }) return null
		val extra = DoubleArray(size)
		var before = 0.0
		for (index in 1 until size) {
			val from = path.cells[index - 1]
			val to = path.cells[index]
			val length = WalkSearch.straight(from, to)
			val wet = LiquidCells.wet(cells, from)
			val swims = LiquidCells.wet(cells, to)
			if (wet || swims) extra[index - 1] = maxOf(0.0, ticks(cells, wet, before, to, LiquidCells.kind(cells, to), length, ticksPerBlock)) / ticksPerBlock
			before = if (swims) before + length else 0.0
		}
		for (index in size - 2 downTo 0) extra[index] += extra[index + 1]
		return extra
	}

	/**
	 * The way [path] was found with these prices, to the goal or one that [endsShort] of it; true when it leads through water no
	 * warp gets over: search again.
	 */
	fun again(cells: WarpCells, path: WalkPath, endsShort: Boolean = false): Boolean {
		val warps = warps ?: return false
		if (tries >= TRIES) return false
		var added = false
		var at = 0
		while (at < path.cells.size) {
			val from = at
			while (at < path.cells.size && LiquidCells.wet(cells, path.cells[at])) at++
			if ((from until at).any { !swum.contains(path.cells[it]) } && !getsOver(cells, path, warps, from, at, endsShort)) {
				for (index in from until at) addAround(path.cells[index])
				added = true
			}
			at++
		}
		if (added) tries++
		return added
	}

	/** A way a little beside has no warp over it either; the banks belong to it. */
	private fun addAround(cell: Long) {
		for (dx in -BESIDE..BESIDE) for (dy in -1..1) for (dz in -BESIDE..BESIDE) swum.add(BlockPos.offset(cell, dx, dy, dz))
	}

	/**
	 * The walk warps from one of the last cells of [path] before cell [from], or where the way begins in the water after a few
	 * strokes, to cell [to] or beyond: [HopScan] says so, which also finds the warp on the way.
	 */
	private fun getsOver(cells: WarpCells, path: WalkPath, warps: Warps, from: Int, to: Int, endsShort: Boolean): Boolean {
		if (to >= path.cells.size) return false
		// From before a climb or leap the walk only looks for warps up to there: over what comes behind it, once the feet are off it.
		val begin = path.ownBefore(from)
		val rest = if (begin == 0) path else path.tail(cells, begin)
		val last = if (from == begin) STROKES else rest.cellArc(from - begin - 1)
		val first = rest.cellArc(maxOf(0, from - begin - LAUNCHES))
		return HopScan(cells, rest).getsOver(first, last, rest.cellArc(to - begin), warps.gear, warps.pace, endsShort, warps.skip)
	}

	companion object {
		/** This many cells before the water a warp over it may start. */
		const val LAUNCHES = 6
		private const val TRIES = 3
		private const val BESIDE = 3
		private const val STROKES = 2.0
	}
}
