package de.xclipsen.ircbridge.hideonleaf

import de.xclipsen.ircbridge.automation.NearBestChoice
import it.unimi.dsi.fastutil.HashCommon
import java.util.Random

/**
 * How far the Hideonleaf macro strays from its best choices ([HideonleafMacroOptions.variation], 0..1): a weighted pick
 * among near-best options, the planner's per-plan route noise, a jitter of the scouting vantage and a short decision
 * pause. Pure and allocation-free (the planner thread uses the route noise). Variation only reorders or weights choices
 * that already passed every check, and variation 0 reproduces the plain best choice without drawing a random number.
 */
internal object HideonleafVariation {
	/** Client-thread source of the variation draws; the planner thread gets its seed through the request instead. */
	val random = Random()

	/** The macro's variation clamped to 0..1 (NaN counts as 0); read on the client thread whenever a choice is made. */
	fun current(): Double = clamp(HideonleafMacroOptions.variation.toDouble())

	fun clamp(variation: Double): Double = NearBestChoice.clamp(variation)

	// ── Weighted pick among near-best options ([NearBestChoice], shared with the Auto Miner) ──

	/** Index of the lowest finite score (the first one on ties), or -1 when there is none. */
	fun bestIndex(scores: DoubleArray): Int = NearBestChoice.bestIndex(scores)

	/** Largest gap above [bestScore] a varied pick accepts: [MAX_GAP_SHARE] of it at variation 1, half that at 0.5. */
	fun maxGap(variation: Double, bestScore: Double): Double = NearBestChoice.maxGap(variation, NearBestChoice.relativeScale(bestScore))

	/** A weighted random choice among near-best [scores], lower is better (see [NearBestChoice.pickNearBest]). */
	fun pickNearBest(scores: DoubleArray, variation: Double, random: Random): Int = NearBestChoice.pickNearBest(scores, variation, random)

	// ── Route noise of the planner ────────────────────────────────────

	/** Uniform noise in [0, 1) for [key] under [seed]: the same pair always gives the same value. */
	fun unit(key: Long, seed: Long): Double = (HashCommon.mix(key xor seed) ushr 11) * UNIT_DOUBLE

	/**
	 * Share of a teleport's base cost a search may add as route noise: the fixed [BASE_ROUTE_NOISE] (near-equal routes
	 * already alternated between searches before the variation existed) plus [variationNoiseShare].
	 */
	fun routeNoiseShare(variation: Double): Double = BASE_ROUTE_NOISE + variationNoiseShare(variation)

	/** The part of [routeNoiseShare] that comes from the variation: up to [VARIATION_ROUTE_NOISE], 0 at variation 0. */
	fun variationNoiseShare(variation: Double): Double = clamp(variation) * VARIATION_ROUTE_NOISE

	/**
	 * Noise ticks for the landing [key] of one search ([seed]): in [0, base · share), so the edge costs base · (1 + share
	 * · u) with u in [0, 1). Never negative, so the planner's lower-bound heuristic stays admissible.
	 */
	fun routeNoise(key: Long, seed: Long, base: Double, share: Double): Double = base * share * unit(key, seed)

	// ── Scouting ──────────────────────────────────────────────────────

	/** Score noise of a scouting vantage (blocks of height; distance costs half a block per block): 2 at 0.5. */
	fun scoutVantageJitter(variation: Double): Double = clamp(variation) * SCOUT_VANTAGE_JITTER

	// ── Decision pause ────────────────────────────────────────────────

	/**
	 * Extra milliseconds of a human decision pause before acting on a new target after a lobby arrival or a kill: drawn
	 * with chance [PAUSE_CHANCE] · variation, uniform up to [PAUSE_MAX_MS] · variation (0–400 ms in 30 % of the decisions
	 * at 0.5), minus the [waitedMs] already spent since that event, so a warmup or another wait is never stacked on top.
	 * 0 when none; variation 0 never pauses and draws nothing.
	 */
	fun decisionPauseMs(variation: Double, waitedMs: Long, random: Random): Long {
		val level = clamp(variation)
		if (level <= 0.0 || random.nextDouble() >= PAUSE_CHANCE * level) return 0L
		val pause = (random.nextDouble() * PAUSE_MAX_MS * level).toLong()
		return (pause - waitedMs.coerceAtLeast(0L)).coerceAtLeast(0L)
	}

	/** A pick may accept up to this share above the best score at variation 1 (25 % at the default 0.5). */
	const val MAX_GAP_SHARE = NearBestChoice.MAX_GAP_SHARE
	/** Softmax temperature per unit of variation, as a share of the best score. */
	const val TEMPERATURE_SHARE = NearBestChoice.TEMPERATURE_SHARE
	/** Route noise share the planner always adds, and the extra share at variation 1 (0.20 in total at 0.5). */
	const val BASE_ROUTE_NOISE = 0.08
	const val VARIATION_ROUTE_NOISE = 0.24
	/** Decision pause at variation 1: chance and longest pause. */
	const val PAUSE_CHANCE = 0.6
	const val PAUSE_MAX_MS = 800.0
	/** Scouting vantage score noise at variation 1. */
	const val SCOUT_VANTAGE_JITTER = 4.0
	private const val UNIT_DOUBLE = 1.0 / (1L shl 53)
}
