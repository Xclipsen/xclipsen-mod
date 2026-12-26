package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos

/**
 * What water costs the ways of one plan (pure, one thread). On foot that is the time a body needs through it ([LiquidPhysics]).
 * With an Aspect in the hotbar a warp may lead over it, which only a finished way can tell: so the first search takes water for
 * land at the price of a warp ([LiquidPhysics.WARP_TICKS]), [again] then looks for that warp along the way found, and where there
 * is none the search runs again with the real price. After [TRIES] of them all water has it.
 */
internal class WaterWay(
	private val water: LiquidPhysics,
	private val gear: WarpGear? = null,
	/** Targets no warp goes to, as [HopScan.step] has them. */
	private val skip: ((Long) -> Boolean)? = null,
) {
	private val swum = LongOpenHashSet()
	private var tries = if (gear == null) TRIES else 0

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

	/** The way [path] was found with these prices; true when it leads through water no warp gets over: search again. */
	fun again(cells: WarpCells, path: WalkPath): Boolean {
		val gear = gear ?: return false
		if (tries >= TRIES) return false
		var added = false
		var at = 0
		while (at < path.cells.size) {
			val from = at
			while (at < path.cells.size && LiquidCells.wet(cells, path.cells[at])) at++
			if ((from until at).any { !swum.contains(path.cells[it]) } && !warps(cells, path, gear, from, at)) {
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

	/** A warp leads from one of the last cells of [path] before cell [from] (or the water itself where it begins there) to one from cell [to] on. */
	private fun warps(cells: WarpCells, path: WalkPath, gear: WarpGear, from: Int, to: Int): Boolean {
		if (to >= path.cells.size) return false
		val left = EtherwarpHops.remainingLengths(path)
		for (index in from - 1 downTo maxOf(0, from - LAUNCHES)) if (warps(cells, path, gear, index, left[index] - left[to])) return true
		return from == 0 && warps(cells, path, gear, 0, left[0] - left[to])
	}

	private fun warps(cells: WarpCells, path: WalkPath, gear: WarpGear, index: Int, over: Double): Boolean {
		val cell = path.cells[index]
		val x = BlockPos.getX(cell) + 0.5
		val y = path.feet[index]
		val z = BlockPos.getZ(cell) + 0.5
		return gear.slot >= 0 && EtherwarpHops.find(cells, x, y + EtherwarpRays.SNEAK_EYE_HEIGHT, z, path, index, gear.range, over - SHORT, CHECKS, skip = skip) != null ||
			gear.transmissionSlot >= 0 && EtherwarpHops.findTransmission(cells, x, y, z, path, index, gear.transmissionRange, over - SHORT, skip = skip) != null
	}

	companion object {
		/** This many cells before the water a warp over it may start. */
		const val LAUNCHES = 6
		private const val TRIES = 3
		private const val BESIDE = 3
		private const val CHECKS = 8
		private const val SHORT = 1.0E-6
	}
}
