package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.travel.BodyStep
import de.xclipsen.ircbridge.automation.travel.WarpChoice
import net.minecraft.core.BlockPos
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Where to go next by [recipe], one goal for the traveler after the other. A known way is taken in legs: always to its
 * farthest place up to [LEG] blocks ahead that is loaded, half as far when no way leads there, down to the very next place.
 * It joins the way at the place nearest to the feet, and does so again wherever they are carried off to. In between the body may
 * have to go on by itself ([moves]) or by an etherwarp of its own ([onto]), or something has to be out of the way first ([dig]). Pure.
 */
internal class RecipeWalk(recipe: SoulRecipe, private val isLoaded: (BlockPos) -> Boolean) {
	private val steps = recipe.steps
	private var step = -1

	/** Instead of a goal: what the body does next by itself. */
	val moves: List<BodyStep>? get() = (steps.getOrNull(step) as? SoulStep.Move)?.points

	/** Instead of a goal: the block to etherwarp onto from where the feet are now. */
	val onto: BlockPos? get() = (steps.getOrNull(step) as? SoulStep.Etherwarp)?.onto

	/** Instead of a goal: the blocks to break where the feet are now; and whether they are the first ones on the way. */
	val dig: SoulStep.Dig? get() = steps.getOrNull(step) as? SoulStep.Dig
	val isFirstDig: Boolean get() = dig != null && steps.take(step).none { it is SoulStep.Dig }

	/** The body does so somewhere ahead, or breaks blocks: no other way leads to the soul before that. */
	val hasMovesAhead: Boolean get() = steps.drop(step + 1).any(::isOnTheSpot)

	/** The goal is where the body goes on by itself, or digs: this very cell. */
	val isExact: Boolean get() = target == points.lastIndex && steps.getOrNull(step + 1)?.let(::isOnTheSpot) == true

	private fun isOnTheSpot(step: SoulStep) = step is SoulStep.Move || step is SoulStep.Etherwarp || step is SoulStep.Dig

	/** The step it is on, a single cell being a way of one place, with the blocks of way from its first place to each. */
	private var points: List<BlockPos> = emptyList()
	private var lengths = DoubleArray(0)

	/** The last place it came to; -1: none yet. */
	private var passed = -1

	/** The leg: the place of the way it begins at, the nearest one it could go to from there, and where it goes. */
	private var from = -1
	private var next = -1
	private var target = -1
	private var ahead = LEG

	/** The places no way led to: only from right before one it is tried once more, so there is an end to it. */
	private val blocked = HashSet<Int>()

	/** The feet are so near to a goal on the way that the next one can be named on the run; not where the way was hard to find. */
	fun isClose(x: Double, y: Double, z: Double): Boolean = ahead == LEG && target in 0 until points.lastIndex && isNear(target, x, y, z, CLOSE)

	/** The next goal for feet at ([x], [y], [z]): the first one, or the one after the last, where they are now. Null for [moves], [onto] and [dig], and at the end. */
	fun goOn(x: Double, y: Double, z: Double): BlockPos? {
		passed = target
		if (passed == points.lastIndex) {
			when (val next = steps.getOrNull(++step)) {
				is SoulStep.Go -> begin(listOf(next.at))
				is SoulStep.Along -> begin(next.points)
				is SoulStep.Move, is SoulStep.Etherwarp, is SoulStep.Dig, null -> return null
			}
		}
		ahead = LEG
		return choose(x, y, z)
	}

	/** No way led to the last goal: another one for feet at ([x], [y], [z]), or null when it was the very next place. */
	fun fallBack(x: Double, y: Double, z: Double): BlockPos? {
		if (target == next) return null
		blocked += target
		ahead = (lengths[target] - lengths[from]) / 2
		return choose(x, y, z)
	}

	private fun begin(way: List<BlockPos>) {
		points = way
		lengths = DoubleArray(way.size)
		for (i in 1 until way.size) lengths[i] = lengths[i - 1] + sqrt(way[i].distSqr(way[i - 1]))
		passed = -1
		blocked.clear()
	}

	private fun choose(x: Double, y: Double, z: Double): BlockPos {
		from = if (passed >= 0 && isNear(passed, x, y, z, STILL_THERE)) passed else nearest(x, y, z)
		next = if (from == passed) from + 1 else from
		target = (next..points.lastIndex).lastOrNull { it !in blocked && lengths[it] - lengths[from] <= ahead && isLoaded(points[it]) } ?: next
		return points[target]
	}

	private fun nearest(x: Double, y: Double, z: Double): Int =
		points.indices.minBy { WarpChoice.estimate(hypot(points[it].x + 0.5 - x, points[it].z + 0.5 - z), points[it].y - y, ticksPerBlock = 1.0) }

	private fun isNear(place: Int, x: Double, y: Double, z: Double, blocks: Double): Boolean = points[place].distToLowCornerSqr(x - 0.5, y, z - 0.5) <= blocks * blocks

	private companion object {
		const val LEG = 40.0

		/** So near the next leg begins on the run. */
		const val CLOSE = 8.0

		/** More than [CLOSE]: a leg that fails may still have moved the feet a little. */
		const val STILL_THERE = 12.0
	}
}
