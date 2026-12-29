package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.longs.LongSet
import it.unimi.dsi.fastutil.longs.LongSets
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import kotlin.math.ceil
import kotlin.math.sqrt

/** Where a [Traveler] brings the feet (pure), also to the ground under water. Two equal goals are the same trip. */
internal sealed interface TravelGoal {
	/** The feet cells the way is planned to. */
	val cells: LongSet

	/** A trip that ends on the feet cell [cell] is there. */
	fun contains(cell: Long): Boolean

	/** What it costs (blocks of way) to end on [cell] instead of one of [cells]; infinite where that is not there. */
	fun detour(cell: Long): Double = Double.POSITIVE_INFINITY

	/** All cells with a [detour] lie within so many blocks of one of [cells]. */
	val reach: Int get() = 0

	/** Straight distance (blocks) from the feet at ([x], [y], [z]). */
	fun distance(x: Double, y: Double, z: Double): Double

	/** The cell of [cells] nearest to the feet at ([x], [y], [z]). */
	fun nearest(x: Double, y: Double, z: Double): Long

	/** The cheapest way [survey] found to it, or null. */
	fun wayIn(survey: WalkSearch): WalkPath.Raw? {
		var best: Long? = null
		var bestCost = Double.MAX_VALUE
		cells.forEach { cell ->
			val over = survey.over(cell)
			val cost = survey.costOf(over)
			if (cost < bestCost) {
				best = over
				bestCost = cost
			}
		}
		return best?.let(survey::pathTo)
	}

	/**
	 * The feet position ([x], [y], [z]). The way leads to its cell, or as near to it as it goes: within [radius] blocks of
	 * the position counts as there.
	 */
	data class Near(val x: Double, val y: Double, val z: Double, val radius: Double) : TravelGoal {
		private val cell = BlockPos.asLong(Mth.floor(x), Mth.floor(y), Mth.floor(z))

		override val cells: LongSet = LongSets.singleton(cell)

		override fun contains(cell: Long): Boolean = distance(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5) <= radius

		override fun detour(cell: Long): Double =
			if (contains(cell)) DETOUR_PER_BLOCK * distance(BlockPos.getX(cell) + 0.5, BlockPos.getY(cell).toDouble(), BlockPos.getZ(cell) + 0.5) else Double.POSITIVE_INFINITY

		override val reach: Int get() = ceil(radius).toInt() + 1

		override fun distance(x: Double, y: Double, z: Double): Double = length(this.x - x, this.y - y, this.z - z)

		override fun nearest(x: Double, y: Double, z: Double): Long = cell
	}

	/** Any of these feet cells (not empty): the spots a module could use, whichever is quickest to reach. */
	data class AnyOf(override val cells: LongSet) : TravelGoal {
		constructor(cell: Long) : this(LongSets.singleton(cell))

		override fun contains(cell: Long): Boolean = cells.contains(cell)

		override fun distance(x: Double, y: Double, z: Double): Double = distance(nearest(x, y, z), x, y, z)

		override fun nearest(x: Double, y: Double, z: Double): Long {
			var best = 0L
			var bestDistance = Double.MAX_VALUE
			cells.forEach { cell ->
				val distance = distance(cell, x, y, z)
				if (distance < bestDistance) {
					best = cell
					bestDistance = distance
				}
			}
			return best
		}
	}

	private companion object {
		/** A goal position that can be reached itself is worth this much more way per block than one beside it. */
		const val DETOUR_PER_BLOCK = 10.0

		fun distance(cell: Long, x: Double, y: Double, z: Double): Double =
			length(BlockPos.getX(cell) + 0.5 - x, BlockPos.getY(cell) - y, BlockPos.getZ(cell) + 0.5 - z)

		fun length(dx: Double, dy: Double, dz: Double): Double = sqrt(dx * dx + dy * dy + dz * dz)
	}
}

/** How a [Traveler] may travel. */
internal class TravelOptions(
	/** Etherwarps and instant transmissions with the hotbar's AOTV, in the Rift with its Aspect of the Leech; false walks all the way. */
	val warps: Boolean = true,
	/** Ladders and vines where no warp leads past them; false stays on the ground. */
	val climbs: Boolean = true,
	/** Jumps up onto ledges and over gaps, as high and far as the body jumps now ([WalkLeap]). */
	val leaps: Boolean = true,
	/**
	 * `/warp` to another place of the island ([TripWarp]) where that shortens the trip, and out of being stuck or in lava. It may change
	 * the server: only for a caller that lets it ([Traveler.isScrolling]) and finds nothing there it would miss after it.
	 */
	val scrolls: Boolean = false,
	/** Mana no warp touches, out of lava neither: the caller needs it. As long as the action bar shows none, there is no warp then. */
	val manaReserve: Int = 0,
	/**
	 * Where no way on foot leads to the goal the trip does not end, as long as etherwarps do ([EtherwarpWay]): straight onto a block from
	 * which it can be walked to, a few in a row, or out of a place nothing else leads out of. Needs [warps].
	 */
	val warpWays: Boolean = false,
)
