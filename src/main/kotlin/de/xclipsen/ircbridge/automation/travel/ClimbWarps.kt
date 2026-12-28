package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.floor

/**
 * Transmissions along the column of one [WalkClimb.Climb] (pure): the body lands in the column and a rung holds it there, so
 * from the landing it goes on with the next one or by hand. The camera keeps the yaw the climb has and only goes up or down
 * the column, against the wall just over the end of the climb where the whole range would lead beyond that.
 *
 * Only landings in the column count, with a rung for the feet, or on the floor it ends on: never over a drop.
 */
internal class ClimbWarps(
	private val cells: WarpCells,
	private val climb: WalkClimb.Climb,
	/** No warp may land there: too close to a pad. */
	private val refused: (cell: Long) -> Boolean = { false },
) {
	/** What a plan knows of them: how far one goes, what it takes, and for how many there is mana. */
	class Gear(val range: Double, val ticks: Double, val most: Int)

	/**
	 * The furthest height one of them may land at. Right over the top rung only where W leads on from there over the wall's edge: it
	 * catches the feet. Before a floor at another side by hand from the last rung, down as well.
	 */
	private val last = when {
		climb.isUp -> if (climb.endsOverWall && climb.highest == climb.toY - 1) climb.toY else climb.toY - 1
		climb.endsBeside && !WalkCells.holds(cells, climb.x, climb.toY - 1, climb.z) -> climb.toY + 1
		else -> climb.toY
	}

	/** The height the last one found has to get to at least: before the camera is there it would go less far. */
	private var least = last

	/** The transmission from the feet at ([x], [y], [z]) that gets furthest along the column with the camera at [yaw], or null when none is worth it. */
	fun find(x: Double, y: Double, z: Double, yaw: Float, range: Double): EtherwarpHops.Hop? {
		val worth = if (climb.isUp) LEAST_UP else LEAST_DOWN
		if (gain(last, y) < worth) return null
		var best = 0.0
		val heights = IntArray(TURNS.size) { NOWHERE }
		for (index in TURNS.indices) {
			val cell = Transmission.landingCell(cells, x, y, z, yaw, pitch(index), range)
			if (cell == EtherwarpRays.NONE || !lands(cell)) continue
			val height = BlockPos.getY(cell)
			// Further from the upright the wall ends it sooner.
			if (gain(height, y) < best) break
			heights[index] = height
			best = gain(height, y)
		}
		if (best < worth) return null
		// The middle of the turns that get there: neither to the last degree upright nor nearly against the wall.
		val good = TURNS.indices.filter { heights[it] != NOWHERE && gain(heights[it], y) == best }
		val at = good[good.size / 2]
		least = if (climb.isUp) heights[at] - 1 else heights[at] + 1
		val look = EtherwarpRays.look(yaw, pitch(at))
		val eyeY = y + EtherwarpRays.STAND_EYE_HEIGHT
		val landing = BlockPos.asLong(climb.x, heights[at], climb.z)
		return EtherwarpHops.Hop(
			landing, landing, 0, yaw, pitch(at), gain(heights[at], y), gain(heights[at], y),
			doubleArrayOf(x + look[0] * range, eyeY + look[1] * range, z + look[2] * range), true,
		)
	}

	/** A click now may land on [cell]: about as far as the one found last. */
	fun takes(cell: Long): Boolean = lands(cell) && gain(BlockPos.getY(cell), least.toDouble()) >= 0.0

	private fun lands(cell: Long): Boolean {
		val y = BlockPos.getY(cell)
		if (BlockPos.getX(cell) != climb.x || BlockPos.getZ(cell) != climb.z || gain(last, y.toDouble()) < 0.0 || refused(cell)) return false
		return WalkClimb.climbs(cells, climb.x, y, climb.z) || y == climb.toY
	}

	/**
	 * Before the feet go up, from the floor under the column (with the camera at [yaw], the climb's) or in front of it: only when it
	 * gets about as far as one from a rung would.
	 */
	fun findFrom(x: Double, y: Double, z: Double, yaw: Float, range: Double): EtherwarpHops.Hop? {
		val isUnder = floor(x).toInt() == climb.x && floor(z).toInt() == climb.z
		return find(x, y, z, if (isUnder) yaw else EtherwarpRays.yawOf(climb.x + 0.5 - x, climb.z + 0.5 - z), range)?.takeIf { it.saved >= minOf(climb.toY - 1 - y, range * SHARE) }
	}

	/** From a rung with the camera at [pitch] the time to turn it to [hop] is worth it as well: meanwhile the body climbs or slides on. */
	fun isWorth(hop: EtherwarpHops.Hop, pitch: Float): Boolean =
		abs(hop.pitch - pitch) < TURN || hop.saved >= (if (climb.isUp) LEAST_UP else LEAST_DOWN) + TURN_BLOCKS

	/** The first one once the feet are in the column, or stand at the edge over it, with the camera at [yaw]. */
	fun first(yaw: Float, range: Double): EtherwarpHops.Hop? {
		val back = if (climb.isUp) 0.0 else EDGE
		val x = climb.x + 0.5 + Integer.signum(BlockPos.getX(climb.from) - climb.x) * back
		val z = climb.z + 0.5 + Integer.signum(BlockPos.getZ(climb.from) - climb.z) * back
		return find(x, WalkCells.feetY(cells, climb.from), z, yaw, range)
	}

	/** Blocks along the climb from the height [from] to [to]. */
	private fun gain(to: Int, from: Double): Double = if (climb.isUp) to - from else from - to

	private fun pitch(index: Int): Float = if (climb.isUp) TURNS[index] - 90.0f else 90.0f - TURNS[index]

	companion object {
		/** Fewer blocks than this go as quick by hand. */
		private const val LEAST_UP = 1.9
		private const val LEAST_DOWN = 3.0
		/** So many more where the camera has further than [TURN] degrees to go. */
		private const val TURN_BLOCKS = 1.5
		private const val TURN = 20.0f
		private const val NOWHERE = Int.MIN_VALUE
		private const val SHARE = 0.6
		/** Blocks from the middle of the column to feet that stand at its edge. */
		private const val EDGE = 0.4
		/** Degrees beside the upright. */
		private val TURNS = floatArrayOf(0.6f, 1.0f, 1.4f, 1.8f, 2.2f, 2.6f, 3.0f, 3.5f, 4.0f, 4.6f, 5.3f, 6.0f, 7.0f, 8.0f, 9.5f, 11.0f, 13.0f, 15.0f, 17.0f, 19.0f, 21.0f, 24.0f, 27.0f, 31.0f, 36.0f)
	}
}
