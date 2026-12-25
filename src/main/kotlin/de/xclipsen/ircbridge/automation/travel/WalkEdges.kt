package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.floor
import kotlin.math.hypot

/**
 * What the ground under a moving body does (pure, unit-tested): whether it still stands after its next move, and where a
 * run off an edge comes down. Feet positions are exact, not cells; moves follow vanilla's physics.
 */
internal object WalkEdges {
	/** The body at feet ([x], [y], [z]) stands: some column under it has a floor within a step below the feet, or a block it would step on or run into. */
	fun supported(cells: WarpCells, x: Double, y: Double, z: Double): Boolean = overColumns(x, z, WalkCells.BODY_HALF_WIDTH - EPSILON) { cx, cz ->
		floorUnder(cells, cx, y, cz)
	}

	/** The middle of the body is over ground: it does not hang over an edge by more than half. */
	fun centred(cells: WarpCells, x: Double, y: Double, z: Double): Boolean = floorUnder(cells, floor(x).toInt(), y, floor(z).toInt())

	private fun floorUnder(cells: WarpCells, x: Int, y: Double, z: Int): Boolean {
		val cell = floor(y + EPSILON).toInt()
		return top(cells, x, cell, z) > 0.0 || top(cells, x, cell - 1, z).let { it > 0.0 && cell - 1 + it >= y - WalkCells.STEP_HEIGHT }
	}

	/** Collision top of the block in a cell (0 without any, also for lava and unknown cells: nothing to stand on). */
	private fun top(cells: WarpCells, x: Int, y: Int, z: Int): Double {
		val info = cells.info(x, y, z)
		return if (info.flags and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) 0.0 else info.top
	}

	/** The body still stands all along a move of ([dx], [dz]) from ([x], [y], [z]). */
	fun staysOn(cells: WarpCells, x: Double, y: Double, z: Double, dx: Double, dz: Double): Boolean {
		val samples = (hypot(dx, dz) / SAMPLE).toInt() + 1
		for (sample in 1..samples) {
			val t = sample.toDouble() / samples
			if (!supported(cells, x + dx * t, y, z + dz * t)) return false
		}
		return true
	}

	/**
	 * A body on the ground at feet ([x], [y], [z]) that moves at ([vx], [vz]) with the keys pushing ([pushX], [pushZ]) per
	 * tick either still stands after [GROUND_TICKS] or falls onto standable ground at most [maxFall] below, nowhere
	 * harmful. [groundKeep] is the share of the run the ground keeps per tick.
	 */
	fun landsSafely(
		cells: WarpCells, x: Double, y: Double, z: Double, vx: Double, vz: Double, pushX: Double, pushZ: Double,
		groundKeep: Double, gravity: Double, maxFall: Double,
	): Boolean {
		val push = hypot(pushX, pushZ)
		val airX = if (push > 0.0) pushX / push * AIR_PUSH else 0.0
		val airZ = if (push > 0.0) pushZ / push * AIR_PUSH else 0.0
		var px = x
		var py = y
		var pz = z
		var runX = vx
		var runZ = vz
		var fall = 0.0
		var ground = true
		for (tick in 1..MAX_TICKS) {
			runX += if (ground) pushX else airX
			runZ += if (ground) pushZ else airZ
			if (blocked(cells, px + runX, py, pz)) runX = 0.0 else px += runX
			if (blocked(cells, px, py, pz + runZ)) runZ = 0.0 else pz += runZ
			val keep = if (ground) groundKeep else AIR_KEEP
			runX *= keep
			runZ *= keep
			if (ground) {
				if (supported(cells, px, py, pz)) {
					if (tick >= GROUND_TICKS) return true
					continue
				}
				ground = false
			}
			fall = (fall + gravity) * FALL_KEEP
			val next = py - fall
			val floor = landing(cells, px, py, next, pz)
			if (floor == HARM) return false
			if (!floor.isNaN()) return y - floor <= maxFall
			py = next
			if (y - py > maxFall) return false
		}
		return false
	}

	/** The highest floor the body meets falling from [from] to [to], NaN when none, [HARM] in or on something harmful. */
	private fun landing(cells: WarpCells, x: Double, from: Double, to: Double, z: Double): Double {
		var best = Double.NaN
		var harmful = false
		overColumns(x, z, WalkCells.BODY_HALF_WIDTH - EPSILON) { cx, cz ->
			for (cell in floor(from - EPSILON).toInt() downTo floor(to).toInt()) {
				val info = cells.info(cx, cell, cz)
				if (info.flags and (WarpBlocks.HARMFUL or WarpBlocks.WATER or WarpBlocks.UNKNOWN) != 0) harmful = true
				if (info.top <= 0.0) continue
				val floor = cell + info.top
				if (floor >= to && (best.isNaN() || floor > best)) best = floor
				break
			}
			false
		}
		return if (harmful) HARM else best
	}

	/** A block stands in the body's way at ([x], [y], [z]), higher than it steps. */
	private fun blocked(cells: WarpCells, x: Double, y: Double, z: Double): Boolean = overColumns(x, z, WalkCells.BODY_HALF_WIDTH - EPSILON) { cx, cz ->
		val cell = floor(y + EPSILON).toInt()
		cell + top(cells, cx, cell, cz) > y + WalkCells.STEP_HEIGHT || top(cells, cx, cell + 1, cz) > 0.0
	}

	/** Whether [test] holds for a column under a body of [half] width around ([x], [z]). */
	private inline fun overColumns(x: Double, z: Double, half: Double, test: (Int, Int) -> Boolean): Boolean {
		for (cx in floor(x - half).toInt()..floor(x + half).toInt()) for (cz in floor(z - half).toInt()..floor(z + half).toInt()) {
			if (test(cx, cz)) return true
		}
		return false
	}

	private const val HARM = Double.NEGATIVE_INFINITY
	private const val EPSILON = 1.0E-3
	private const val SAMPLE = 0.25
	private const val GROUND_TICKS = 4
	private const val MAX_TICKS = 60

	/** Vanilla in the air: the run keeps this share per tick, the keys push this much, the fall keeps this share. */
	private const val AIR_KEEP = 0.91
	private const val AIR_PUSH = 0.025
	private const val FALL_KEEP = 0.98
}
