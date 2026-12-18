package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.HashCommon

/**
 * The planner's per-search route noise: a small positive per-landing share on teleport costs, so near-equal routes
 * alternate between searches, more so with the host's variation (0..1, [TravelPlanRequest.routeVariation]). Pure and
 * allocation-free; deterministic per search seed and key, so the planner thread needs no random source of its own.
 */
internal object RouteNoise {
	/** A variation clamped to 0..1 (NaN counts as 0). */
	fun clamp(variation: Double): Double = if (variation.isNaN()) 0.0 else variation.coerceIn(0.0, 1.0)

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

	/** Route noise share the planner always adds, and the extra share at variation 1 (0.20 in total at 0.5). */
	const val BASE_ROUTE_NOISE = 0.08
	const val VARIATION_ROUTE_NOISE = 0.24
	private const val UNIT_DOUBLE = 1.0 / (1L shl 53)
}
