package de.xclipsen.ircbridge.automation

import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * A weighted random pick among near-best options, for macros that stray from their best choice by a variation 0..1
 * (Hideonleaf's targets, the Auto Miner's next block). Scores are costs, lower is better; a macro that maximises a gain
 * passes the negated gains. Gaps are measured in a score scale: by default the best score itself (a relative gap), or
 * one the caller passes when its scores sit near 0. Pure and allocation-free; variation 0 returns the plain best choice
 * without drawing a random number, and every variation only reorders or weights choices that already passed every check.
 */
object NearBestChoice {
	/** The variation clamped to 0..1 (NaN counts as 0). */
	fun clamp(variation: Double): Double = if (variation.isNaN()) 0.0 else variation.coerceIn(0.0, 1.0)

	/** Index of the lowest finite score (the first one on ties), or -1 when there is none. */
	fun bestIndex(scores: DoubleArray): Int {
		var best = -1
		for (i in scores.indices) {
			val score = scores[i]
			if (score.isFinite() && (best < 0 || score < scores[best])) best = i
		}
		return best
	}

	/** The default scale: the best score itself, at least [MIN_SCALE] (a best score near 0 leaves no room to vary). */
	fun relativeScale(bestScore: Double): Double = max(abs(bestScore), MIN_SCALE)

	/** Largest gap above the best a varied pick accepts: [MAX_GAP_SHARE] of [scale] at variation 1, half that at 0.5. */
	fun maxGap(variation: Double, scale: Double): Double = clamp(variation) * MAX_GAP_SHARE * scale

	/**
	 * Index of a weighted random choice among [scores] (lower is better; NaN and infinite entries are never chosen),
	 * with gaps measured relative to the best score ([relativeScale]). Variation 0 returns [bestIndex] without drawing.
	 * Otherwise every entry at most [maxGap] above the best may be drawn, weighted exp(-gap / T) with T = variation ·
	 * [TEMPERATURE_SHARE] · scale: at 0.5 an entry 10 % worse than the best has 0.29 of its weight, one 20 % worse 0.08.
	 * One draw per call; -1 when no entry is finite.
	 */
	fun pickNearBest(scores: DoubleArray, variation: Double, random: Random): Int = pick(scores, variation, random, RELATIVE)

	/** [pickNearBest] with gaps measured in [scale] score units instead of relative to the best score. */
	fun pickNearBest(scores: DoubleArray, variation: Double, random: Random, scale: Double): Int =
		pick(scores, variation, random, max(scale, MIN_SCALE_UNITS))

	private fun pick(scores: DoubleArray, variation: Double, random: Random, scale: Double): Int {
		val best = bestIndex(scores)
		val level = clamp(variation)
		if (best < 0 || level <= 0.0) return best
		val bestScore = scores[best]
		val unit = if (scale == RELATIVE) relativeScale(bestScore) else scale
		val margin = maxGap(level, unit)
		val temperature = level * TEMPERATURE_SHARE * unit
		var total = 0.0
		for (score in scores) {
			if (score.isFinite() && score - bestScore <= margin) total += exp(-(score - bestScore) / temperature)
		}
		var rest = random.nextDouble() * total
		for (i in scores.indices) {
			val score = scores[i]
			if (!score.isFinite() || score - bestScore > margin) continue
			rest -= exp(-(score - bestScore) / temperature)
			if (rest < 0.0) return i
		}
		return best
	}

	/** A pick may accept up to this share of the scale above the best score at variation 1 (25 % at 0.5). */
	const val MAX_GAP_SHARE = 0.5
	/** Softmax temperature per unit of variation, as a share of the scale. */
	const val TEMPERATURE_SHARE = 0.16
	/** Smallest relative scale. */
	private const val MIN_SCALE = 1.0
	/** Smallest explicit scale, so a temperature never reaches 0. */
	private const val MIN_SCALE_UNITS = 1.0E-9
	/** Marks the relative scale inside [pick]; explicit scales are always positive. */
	private const val RELATIVE = -1.0
}
