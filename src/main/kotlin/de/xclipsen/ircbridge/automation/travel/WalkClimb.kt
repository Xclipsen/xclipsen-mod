package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpBlocks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor

/**
 * Ladders and vines as a part of a way (pure, any thread): the climbs that begin at a standing cell, for [WalkSearch], with
 * what they take. [ClimbDrive] moves the body over one. The numbers are measured on the game's own blocks (`BlockClimbTest`).
 *
 * A climb runs along one column of cells: a ladder on the same wall all the way, an open trapdoor over it on that wall, or
 * vines (going up with a whole block behind them, which the feet push against); a gap ends it. Up, the feet enter at the floor
 * or in the middle of a ladder and leave over the wall's upper edge or onto a floor beside it. Down, they enter through the
 * side of a ladder that goes on above the floor, or over the edge onto one that ends at it, and leave onto a floor beside it
 * or below. Scaffolding goes by other keys and is left out.
 */
internal class WalkClimb(
	private val cells: WarpCells,
	private val physics: WalkPhysics = WalkPhysics.VANILLA,
	/** What there is to go along a column by transmission ([ClimbWarps]), null when it is all by hand. */
	private val warps: ClimbWarps.Gear? = null,
) {
	/** A climb from the standing cell [from] to [to] through the column ([x], [z]). */
	class Climb(
		val from: Long,
		val to: Long,
		val x: Int,
		val z: Int,
		/** The side of the column the feet push against going up, and that a ladder hangs on (index into [WalkCells.DIRECTIONS_X], 0..3). */
		val wall: Int,
		/** The heights of its lowest and highest rung. */
		val lowest: Int,
		val highest: Int,
		/** A ladder, whose plate takes room at the [wall]. */
		val ladder: Boolean,
	) {
		val fromY: Int get() = BlockPos.getY(from)
		val toY: Int get() = BlockPos.getY(to)
		val isUp: Boolean get() = toY > fromY

		/** The feet leave the column at its end, off to a floor beside it. */
		val endsBeside: Boolean get() = BlockPos.getX(to) != x || BlockPos.getZ(to) != z

		/** Up over the edge of the wall they push against, not off to another side. */
		val endsOverWall: Boolean get() = isUp && BlockPos.getX(to) - x == WalkCells.DIRECTIONS_X[wall] && BlockPos.getZ(to) - z == WalkCells.DIRECTIONS_Z[wall]

		/** Ticks from the run up to it to the run on from its end, by hand. */
		val ticks: Double get() = ticks(fromY, toY)

		/** By hand the feet do not get in there: only a transmission from the edge does. */
		var isByWarp = false
	}

	/** Every climb from the standing cell ([x], [y], [z]), with its price: the blocks of a flat run in its time, as in [WalkSearch]. */
	fun from(x: Int, y: Int, z: Int, visit: (Climb, Double) -> Unit) {
		// Vines at the floor, or down to a block above it, over the cell itself.
		if (climbs(x, y, z)) up(x, y, z, x, z, y, visit) else if (climbs(x, y + 1, z)) up(x, y, z, x, z, y + 1, visit)
		for (direction in 0 until 4) {
			val cx = x + WalkCells.DIRECTIONS_X[direction]
			val cz = z + WalkCells.DIRECTIONS_Z[direction]
			if ((cells.flags(cx, y - 1, cz) or cells.flags(cx, y, cz) or cells.flags(cx, y + 1, cz)) and (WarpBlocks.CLIMB or WarpBlocks.HATCH) == 0) continue
			// A cell one can stand in begins its own climbs.
			if (!fits(cx, y, cz) || WalkCells.standable(cells, cx, y, cz)) continue
			if (climbs(cx, y, cz)) {
				// The plate of a ladder on this side is in the way.
				if (wallOf(cx, y, cz) == direction xor 1) continue
				// Whoever comes over a hole sinks a little before they hold on: past a rung with nothing under it.
				if (climbs(cx, y - 1, cz) || WalkCells.holds(cells, cx, y - 1, cz)) up(x, y, z, cx, cz, y, visit)
				// The plate behind it stops the feet, unless they step up onto it; a plate beside it does not.
				val wall = wallOf(cx, y, cz)
				val stops = wall == direction && (physics.stepHeight < 1.0 || climbs(cx, y + 1, cz))
				if (climbs(cx, y - 1, cz) && wallOf(cx, y - 1, cz) == wall) if (stops) down(x, y, z, cx, cz, direction, visit) else overEdge(x, y, z, cx, cz, direction, visit)
			} else if (climbs(cx, y + 1, cz)) {
				if (WalkCells.holds(cells, cx, y - 1, cz) && wallOf(cx, y + 1, cz) != direction xor 1) up(x, y, z, cx, cz, y + 1, visit)
			} else if (climbs(cx, y - 1, cz)) {
				overEdge(x, y, z, cx, cz, direction, visit)
			}
		}
	}

	/** The climb between two standing cells of a path as [from] finds it; null once the blocks changed. */
	fun between(from: Long, to: Long): Climb? {
		var found: Climb? = null
		from(BlockPos.getX(from), BlockPos.getY(from), BlockPos.getZ(from)) { climb, _ ->
			if (climb.to == to && climb.ticks < (found?.ticks ?: Double.MAX_VALUE)) found = climb
		}
		return found
	}

	/** Up the column ([cx], [cz]) from the rung at [lowest]: at the floor, or a jump above it. */
	private fun up(x: Int, y: Int, z: Int, cx: Int, cz: Int, lowest: Int, visit: (Climb, Double) -> Unit) {
		if (lowest > y && (physics.jumpHeight < lowest - WalkCells.feetY(cells, x, y, z) + JUMP_OVER || !fits(cx, lowest, cz))) return
		val ladder = wallOf(cx, lowest, cz)
		for (wall in 0 until 4) {
			if (ladder >= 0 && wall != ladder) continue
			val wx = cx + WalkCells.DIRECTIONS_X[wall]
			val wz = cz + WalkCells.DIRECTIONS_Z[wall]
			var height = lowest
			while (height - lowest < MAX_HEIGHT && climbs(cx, height, cz) && wallOf(cx, height, cz) == ladder && (ladder >= 0 || isWhole(wx, height, wz)) && fits(cx, height + 1, cz)) {
				height++
				// The feet are at `height` now, over the rung below it.
				if (height < y + MIN_HEIGHT) continue
				val rungs = lowest to height - 1
				if (give(x, y, z, wx, height, wz, cx, cz, wall, rungs, ladder >= 0, visit)) break
				// Vines hold the feet at their upper end only where they go on, a ladder's plate carries them.
				if (ladder >= 0 || climbs(cx, height, cz)) beside(x, y, z, cx, height, cz, wall, rungs, ladder >= 0, visit)
				if (ladder >= 0 && !climbs(cx, height, cz) && physics.stepHeight >= 1.0 && fits(cx, height + 1, cz)) {
					// From a ladder's upper edge a step up over one more block.
					give(x, y, z, wx, height + 1, wz, cx, cz, wall, rungs, true, visit)
				}
			}
		}
	}

	/** Down over the edge, or where the feet do not get in there by a transmission from the edge. */
	private fun overEdge(x: Int, y: Int, z: Int, cx: Int, cz: Int, direction: Int, visit: (Climb, Double) -> Unit) {
		if (mayGoOver(cx, y, cz)) return down(x, y, z, cx, cz, direction, visit)
		val range = warps?.range ?: return
		down(x, y, z, cx, cz, direction) { climb, price ->
			climb.isByWarp = true
			if (range == ANY_RANGE || ClimbWarps(cells, climb).first(EtherwarpRays.yawOf((cx - x).toDouble(), (cz - z).toDouble()), range) != null) visit(climb, price)
		}
	}

	/** Down the column ([cx], [cz]), entered towards [direction]. */
	private fun down(x: Int, y: Int, z: Int, cx: Int, cz: Int, direction: Int, visit: (Climb, Double) -> Unit) {
		val ladder = wallOf(cx, y - 1, cz)
		val wall = if (ladder >= 0) ladder else direction xor 1
		val highest = if (climbs(cx, y, cz)) y else y - 1
		var height = y - 1
		while (y - height < MAX_HEIGHT && climbs(cx, height, cz) && wallOf(cx, height, cz) == ladder) {
			if (!fits(cx, height, cz)) return
			if (y - height >= MIN_HEIGHT && land(x, y, z, cx, height, cz, wall, height to highest, ladder >= 0, visit)) return
			height--
		}
		// Off the lower end onto the floor below it.
		for (feet in height downTo height + 1 - minOf(physics.maxDrop, WalkPhysics.SHORT_DROP)) {
			if (!fits(cx, feet, cz) || land(x, y, z, cx, feet, cz, wall, height + 1 to highest, ladder >= 0, visit)) return
		}
	}

	/** Down at height [y] in the column: the climb ends where it holds the feet (true), or leaves onto a floor beside it. */
	private fun land(
		x: Int, y: Int, z: Int, cx: Int, height: Int, cz: Int, wall: Int, rungs: Pair<Int, Int>, ladder: Boolean, visit: (Climb, Double) -> Unit,
	): Boolean {
		if (give(x, y, z, cx, height, cz, cx, cz, wall, rungs, ladder, visit)) return true
		if (height >= rungs.first || WalkCells.holds(cells, cx, height - 1, cz)) beside(x, y, z, cx, height, cz, if (ladder) wall else -1, rungs, ladder, visit)
		return !WalkCells.passable(cells.flags(cx, height - 1, cz)) && !climbs(cx, height - 1, cz)
	}

	/** Off sideways at the feet's height [height], to all sides but the [wall]. */
	private fun beside(
		x: Int, y: Int, z: Int, cx: Int, height: Int, cz: Int, wall: Int, rungs: Pair<Int, Int>, ladder: Boolean, visit: (Climb, Double) -> Unit,
	) {
		for (side in 0 until 4) {
			val fx = cx + WalkCells.DIRECTIONS_X[side]
			val fz = cz + WalkCells.DIRECTIONS_Z[side]
			if (side == wall || !WalkCells.standable(cells, fx, height, fz) || height - WalkCells.feetY(cells, fx, height, fz) > LEVEL) continue
			give(x, y, z, fx, height, fz, cx, cz, if (wall >= 0) wall else side xor 1, rungs, ladder, visit)
		}
	}

	private fun give(
		x: Int, y: Int, z: Int, tx: Int, ty: Int, tz: Int, cx: Int, cz: Int, wall: Int, rungs: Pair<Int, Int>, ladder: Boolean, visit: (Climb, Double) -> Unit,
	): Boolean {
		if (!WalkCells.standable(cells, tx, ty, tz)) return false
		val climb = Climb(BlockPos.asLong(x, y, z), BlockPos.asLong(tx, ty, tz), cx, cz, wall, rungs.first, rungs.second, ladder)
		visit(climb, ticks(climb.fromY, climb.toY, climb.endsBeside, warps) * physics.runSpeed)
		return true
	}

	/**
	 * Over the edge at height [y] onto a climbable block that ends at it. Between a ladder's plate and a wall across from it the
	 * body has a fifth of a block to spare: only one that sneaks in shorter steps than that gets in there.
	 */
	private fun mayGoOver(x: Int, y: Int, z: Int): Boolean {
		val wall = wallOf(x, y - 1, z)
		return wall < 0 || physics.speed <= NARROW || WalkCells.passable(cells.flags(x - WalkCells.DIRECTIONS_X[wall], y - 1, z - WalkCells.DIRECTIONS_Z[wall]))
	}

	private fun fits(x: Int, y: Int, z: Int): Boolean = Transmission.noCollision(cells, x + 0.5, y.toDouble(), z + 0.5)

	/** A body with its feet in the cell climbs: a ladder, vines, or an open trapdoor over a ladder on the same wall. */
	private fun climbs(x: Int, y: Int, z: Int): Boolean = climbs(cells, x, y, z)

	private fun wallOf(x: Int, y: Int, z: Int): Int = wallOf(cells, x, y, z)

	/** The cell is filled over its whole height where a body beside it pushes. */
	private fun isWhole(x: Int, y: Int, z: Int): Boolean {
		val info = cells.info(x, y, z)
		return info.flags and WarpBlocks.UNKNOWN == 0 && info.floor >= 1.0
	}

	companion object {
		/** Kind of a path's move over a climb, beside [WalkCells.WALK] and the others. */
		const val CLIMB = 4

		const val UP_TICKS = 10.0
		const val UP_TICKS_PER_BLOCK = 8.5
		const val DOWN_TICKS = 25.0
		const val DOWN_TICKS_PER_BLOCK = 6.7
		/** With transmissions, beside them: getting on and off, and the turn from upright to a floor at the side. */
		private const val WARP_TICKS = 9.0
		private const val WARP_BESIDE_TICKS = 10.0
		/** Along a column one goes this much less than its range. */
		private const val SHORT_OF = 2.0

		/** For [ClimbWarps.Gear.range]: every climb that some transmission may begin. */
		const val ANY_RANGE = Double.POSITIVE_INFINITY

		/** Lower steps and falls are the walk's own. */
		private const val MIN_HEIGHT = 2
		private const val MAX_HEIGHT = 64
		private const val LEVEL = 0.6
		/** A jump brings the feet this far over the lower edge of the first rung. */
		private const val JUMP_OVER = 0.05
		private const val PLATE = 0.7
		private const val NARROW = 0.3

		/** Ticks of a climb between these heights by hand or, where that is quicker, with transmissions for all of it but its last blocks. */
		fun ticks(fromY: Int, toY: Int, endsBeside: Boolean, warps: ClimbWarps.Gear?): Double {
			var best = ticks(fromY, toY)
			if (warps == null) return best
			val aBlock = if (toY > fromY) UP_TICKS_PER_BLOCK else DOWN_TICKS_PER_BLOCK
			for (count in 1..warps.most) {
				val left = maxOf(1.0, abs(toY - fromY) - count * (floor(warps.range) - SHORT_OF))
				best = minOf(best, WARP_TICKS + (if (endsBeside) WARP_BESIDE_TICKS else 0.0) + count * warps.ticks + left * aBlock)
				if (left == 1.0) break
			}
			return best
		}

		private fun ticks(fromY: Int, toY: Int): Double =
			if (toY > fromY) UP_TICKS + UP_TICKS_PER_BLOCK * (toY - fromY) else DOWN_TICKS + DOWN_TICKS_PER_BLOCK * (fromY - toY)

		/** Blocks of way a climb counts as in a [WalkPath]: a block a tick, as run at Speed 400. No warp past it saves less than it costs. */
		fun length(fromY: Int, toY: Int): Double = ticks(fromY, toY)

		/** A body with its feet in the cell climbs. */
		fun climbs(cells: WarpCells, x: Int, y: Int, z: Int): Boolean {
			val flags = cells.flags(x, y, z)
			if (flags and (WarpBlocks.WATER or WarpBlocks.HARMFUL) != 0) return false
			if (flags and WarpBlocks.CLIMB != 0) return true
			if (flags and WarpBlocks.HATCH == 0 || cells.flags(x, y - 1, z) and WarpBlocks.CLIMB == 0) return false
			val wall = wallOf(cells, x, y, z)
			return wall >= 0 && wall == wallOf(cells, x, y - 1, z)
		}

		/** The side of its cell the plate of a ladder or an open trapdoor stands at (index into [WalkCells.DIRECTIONS_X]); -1 for vines, which have none. */
		private fun wallOf(cells: WarpCells, x: Int, y: Int, z: Int): Int {
			val boxes = cells.info(x, y, z).boxes
			return when {
				boxes.size < 6 -> -1
				boxes[0] > PLATE -> 0
				boxes[3] < 1.0 - PLATE -> 1
				boxes[2] > PLATE -> 2
				boxes[5] < 1.0 - PLATE -> 3
				else -> -1
			}
		}
	}
}
