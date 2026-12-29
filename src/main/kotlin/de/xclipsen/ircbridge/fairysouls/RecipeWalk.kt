package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.travel.WarpChoice
import net.minecraft.core.BlockPos
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Where to go next by [recipe], one goal for the traveler after the other. A known way is taken in legs: always to its
 * farthest place up to [LEG] blocks ahead that is loaded, half as far when no way leads there, down to the very next place.
 * It joins the way at the place nearest to the feet, and does so again wherever they are carried off to. Pure.
 */
internal class RecipeWalk(recipe: SoulRecipe, private val isLoaded: (BlockPos) -> Boolean) {
	/** The steps still to come; a single cell is a way of one place. */
	private val ways = recipe.steps.map { step ->
		when (step) {
			is SoulStep.Go -> listOf(step.at)
			is SoulStep.Along -> step.points
		}
	}.iterator()

	/** The step it is on, with the blocks of way from its first place to each. */
	private var points: List<BlockPos> = emptyList()
	private var lengths = DoubleArray(0)

	/** The last place it came to, and the farthest one so far; -1: none yet. */
	private var passed = -1
	private var farthest = -1

	/** The leg: the place of the way it begins at, the nearest one it could go to from there, and where it goes. */
	private var from = -1
	private var next = -1
	private var target = -1
	private var ahead = LEG

	/** Legs without a way since the farthest place was reached. */
	private var misses = 0

	/** The feet are so near to a goal on the way that the next one can be named on the run; not where the way was hard to find. */
	fun isClose(x: Double, y: Double, z: Double): Boolean = misses == 0 && target in 0 until points.lastIndex && isNear(target, x, y, z, CLOSE)

	/** The next goal for feet at ([x], [y], [z]): the first one, or the one after the last, where they are now. Null at the end. */
	fun goOn(x: Double, y: Double, z: Double): BlockPos? {
		passed = target
		if (passed > farthest) {
			farthest = passed
			misses = 0
		}
		if (passed == points.lastIndex) begin(if (ways.hasNext()) ways.next() else return null)
		ahead = LEG
		return choose(x, y, z)
	}

	/** No way led to the last goal: another one for feet at ([x], [y], [z]), or null when there is none. */
	fun fallBack(x: Double, y: Double, z: Double): BlockPos? {
		if (++misses > MOST_MISSES) return null
		if (start(x, y, z) != from) ahead = LEG // A `/warp` was to help, and the way is joined anew.
		else if (target == next) return null
		else ahead = (lengths[target] - lengths[from]) / 2
		return choose(x, y, z)
	}

	private fun begin(way: List<BlockPos>) {
		points = way
		lengths = DoubleArray(way.size)
		for (i in 1 until way.size) lengths[i] = lengths[i - 1] + sqrt(way[i].distSqr(way[i - 1]))
		passed = -1
		farthest = -1
		misses = 0
	}

	private fun choose(x: Double, y: Double, z: Double): BlockPos {
		from = start(x, y, z)
		next = if (from == passed) from + 1 else from
		target = (next..points.lastIndex).lastOrNull { lengths[it] - lengths[from] <= ahead && isLoaded(points[it]) } ?: next
		return points[target]
	}

	/** Where the feet are on the way: at the place they came to, or else at the nearest one. */
	private fun start(x: Double, y: Double, z: Double): Int =
		if (passed >= 0 && isNear(passed, x, y, z, STILL_THERE)) passed
		else points.indices.minBy { WarpChoice.estimate(hypot(points[it].x + 0.5 - x, points[it].z + 0.5 - z), points[it].y - y, ticksPerBlock = 1.0) }

	private fun isNear(place: Int, x: Double, y: Double, z: Double, blocks: Double): Boolean = points[place].distToLowCornerSqr(x - 0.5, y, z - 0.5) <= blocks * blocks

	private companion object {
		const val LEG = 40.0
		const val CLOSE = 8.0
		const val STILL_THERE = 12.0

		/** More than the five halvings of a [LEG], for the feet may be carried off in between. */
		const val MOST_MISSES = 8
	}
}
