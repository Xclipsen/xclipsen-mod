package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.TransmissionFlags
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/**
 * What the ground under a moving body does (pure, unit-tested): whether it still stands after its next move, and where it
 * comes to rest once the keys are up ([WalkMotion]). Feet positions are exact, not cells.
 */
internal object WalkEdges {
	/** The body at feet ([x], [y], [z]) stands: some column under it has a floor within a step below the feet, or a block it would step on or run into. */
	fun supported(cells: WarpCells, x: Double, y: Double, z: Double): Boolean = overColumns(x, z, WalkCells.BODY_HALF_WIDTH - TOUCH) { cx, cz ->
		floorUnder(cells, cx, y, cz)
	}

	/** The middle of the body is over ground or the next step of a slope: it does not hang over an edge by more than half. */
	fun centred(cells: WarpCells, x: Double, y: Double, z: Double): Boolean =
		floorUnder(cells, floor(x).toInt(), y, floor(z).toInt(), WalkCells.SLOPE_STEP)

	private fun floorUnder(cells: WarpCells, x: Int, y: Double, z: Int, step: Double = WalkCells.STEP_HEIGHT): Boolean {
		val cell = floor(y + EPSILON).toInt()
		if (top(cells, x, cell, z) > 0.0) return true
		return (cell - 1 downTo floor(y - step - EPSILON).toInt()).any { at -> top(cells, x, at, z).let { it > 0.0 && at + it >= y - step - EPSILON } }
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

	/** What a body does with the keys up ([slide]). */
	enum class Rest { STAYS, LANDS, FALLS, HARMS }

	/**
	 * Where [body] comes to rest with the keys up, [from] the height of the last ground it stood on: it [Rest.STAYS] on the
	 * ground (steps down within [WalkCells.STEP_HEIGHT] included), [Rest.LANDS] after a fall of at most [MAX_HOP] blocks
	 * where [way] goes on ([WalkFollower.onWay]: over the steps of a slope, off a planned drop), or [Rest.FALLS] elsewhere
	 * or deeper. [Rest.HARMS]: something harmful or unloaded touches it on the way, or water it falls into where [way] does not
	 * lead through it ([WalkFollower.throughWater]). [grazes] is called where it slides up onto something higher than [way]
	 * ([WalkFollower.above], from where [body] was placed) or touches something harmful on the turn of a move ([turnHarms]).
	 */
	fun slide(cells: WarpCells, body: WalkMotion, from: Double, way: WalkFollower?, grazes: ((harms: Boolean) -> Unit)? = null): Rest {
		var ground = from
		var fell = false
		var y = body.y
		repeat(MAX_TICKS) {
			// Nothing falls on a turn: harm below the feet counts only where a move ends.
			if (grazes != null) {
				val harms = turnHarms(cells, body)
				if (harms || body.y > y + RISE && way?.above(body.y, body.gone) == true) grazes(harms)
			}
			y = body.y
			val fall = ground - body.y
			val touched = touched(cells, body)
			if (touched and (WarpBlocks.HARMFUL or WarpBlocks.UNKNOWN) != 0) return Rest.HARMS
			if (touched and WarpBlocks.WATER != 0 && (fell || !body.onGround)) return if (way?.throughWater(body.x, body.y, body.z) == true) Rest.LANDS else Rest.HARMS
			if (fall > MAX_HOP) return Rest.FALLS
			if (body.onGround) {
				if (fall > WalkCells.STEP_HEIGHT + EPSILON) fell = true
				ground = body.y
				// The tick that leaves an edge still ends on the ground: only the next one falls.
				if (hypot(body.vx, body.vz) * WalkFollower.coastFactor(body.friction) < AT_REST && supported(cells, body.x, body.y, body.z)) {
					return if (!fell) Rest.STAYS else if (way?.onWay(body.x, body.y, body.z) == true) Rest.LANDS else Rest.FALLS
				}
			}
			body.tick(0.0, 0.0)
		}
		return if (fell || !body.onGround) Rest.FALLS else Rest.STAYS
	}

	/**
	 * The flags of all blocks the body is in or on. Lava or fire below the feet only once its middle comes near it ([RIM]): a body
	 * on the rim of a block hangs over it unharmed, as over any other edge.
	 */
	private fun touched(cells: WarpCells, body: WalkMotion): Int {
		var flags = 0
		val feet = floor(body.y + EPSILON).toInt()
		overColumns(body.x, body.z, WalkCells.BODY_HALF_WIDTH - EPSILON) { cx, cz ->
			for (cy in floor(body.y - EPSILON).toInt()..floor(body.y + 1.0).toInt()) {
				val info = cells.info(cx, cy, cz)
				val beside = cy < feet && info.top == 0.0 && maxOf(abs(body.x - cx - 0.5), abs(body.z - cz - 0.5)) > 0.5 + RIM
				flags = flags or if (beside) info.flags and WarpBlocks.HARMFUL.inv() else info.flags
			}
			false
		}
		return flags
	}

	/** The last move of [body] touched something harmful on its turn ([WalkMotion.turnX]). A full block (magma) hurts from above only. */
	private fun turnHarms(cells: WarpCells, body: WalkMotion): Boolean =
		overColumns(body.turnX, body.turnZ, WalkCells.BODY_HALF_WIDTH + TURN_MARGIN) { cx, cz ->
			(floor(body.y + EPSILON).toInt()..floor(body.y + 1.0).toInt()).any {
				val info = cells.info(cx, it, cz)
				info.flags and WarpBlocks.HARMFUL != 0 && info.aotv and TransmissionFlags.FULL_CUBE == 0
			}
		}

	/** Whether [test] holds for a column under a body of [half] width around ([x], [z]). */
	private inline fun overColumns(x: Double, z: Double, half: Double, test: (Int, Int) -> Boolean): Boolean {
		for (cx in floor(x - half).toInt()..floor(x + half).toInt()) for (cz in floor(z - half).toInt()..floor(z + half).toInt()) {
			if (test(cx, cz)) return true
		}
		return false
	}

	/** Deepest fall of a hop down a slope: short of where a fall stops the run. */
	private const val MAX_HOP = WalkFalls.STOP_BLOCKS - 0.5
	private const val EPSILON = 1.0E-3
	/** The middle of the body keeps this far (blocks) from lava or fire below its feet: half of what hangs over the rim then. */
	private const val RIM = 0.15
	/** A sneaking body hangs on to its edge by a hair (vanilla). */
	private const val TOUCH = 1.0E-7
	/** The camera is not quite where the keys were looked at for: a turn keeps this far (blocks) from harm. */
	private const val TURN_MARGIN = 0.05
	private const val SAMPLE = 0.25
	private const val MAX_TICKS = 60
	/** Up by more than this in a tick is a step (into one while falling, less than its height). */
	const val RISE = 0.05
	/** A slide this short is over: vanilla drops the motion. On an edge the last hundredth of a block decides. */
	private const val AT_REST = 0.005
}
