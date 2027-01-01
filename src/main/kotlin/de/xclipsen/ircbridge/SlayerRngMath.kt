package de.xclipsen.ircbridge

import kotlin.math.ceil
import kotlin.math.min

/** When to take the selected drop out of the RNG meter, for the most drops per boss. Pure. */
internal object SlayerRngMath {
	private const val MAX_STEPS = 1_000_000
	/** A later removal has to be this much better. */
	private const val MIN_GAIN = 1.0 + 0.0005

	private data class Question(val goal: Long, val gain: Long, val baseChance: Double, val useMagicFind: Boolean, val magicFind: Int)

	private var answered: Pair<Question, Long>? = null

	/** The meter XP at which to remove the drop; [goalNeeded] means never. The HUD asks several times a frame, so the last answer is kept. */
	fun removalThreshold(goalNeeded: Long, gainPerBoss: Long, baseChance: Double, useMagicFind: Boolean, magicFind: Int): Long {
		if (goalNeeded <= 0L || gainPerBoss <= 0L || baseChance <= 0.0) return goalNeeded
		val question = Question(goalNeeded, gainPerBoss, baseChance, useMagicFind, magicFind)
		answered?.let { (asked, threshold) -> if (asked == question) return threshold }
		return compute(question).also { answered = question to it }
	}

	/**
	 * Before the removal the chance grows with the meter and a drop empties it; after it the chance is the plain one and
	 * the full meter gives the drop for sure. [reached], [drops] and [bosses] hold the first part up to a step, so every
	 * step is tried in one pass.
	 */
	private fun compute(question: Question): Long {
		val goal = question.goal
		val steps = ceil(goal.toDouble() / question.gain).coerceAtMost(MAX_STEPS.toDouble()).toInt().coerceAtLeast(1)
		val plain = chance(question, 0L, selected = false)
		var reached = 1.0
		var drops = 0.0
		var bosses = 0.0
		var best = 0L
		var bestValue = Double.NEGATIVE_INFINITY
		for (step in 0..steps) {
			val left = steps - step
			val value = (drops + reached * (1.0 + left * plain)) / (bosses + reached * (1.0 + left)).coerceAtLeast(1.0)
			val meter = min(goal, step * question.gain)
			if (value > bestValue * MIN_GAIN) {
				bestValue = value
				best = meter
			}
			val selected = chance(question, meter, selected = true)
			drops += reached * selected
			bosses += reached
			reached *= 1.0 - selected
		}
		return best
	}

	private fun chance(question: Question, meter: Long, selected: Boolean): Double {
		val multiplier = if (selected) 1.0 + 2.0 * meter / question.goal else 1.0
		val chance = (question.baseChance * multiplier).coerceIn(0.0, 1.0)
		val found = if (question.useMagicFind && chance < 0.05) chance * (1.0 + question.magicFind.coerceIn(0, 900) / 100.0) else chance
		return found.coerceIn(0.0, 1.0)
	}
}
