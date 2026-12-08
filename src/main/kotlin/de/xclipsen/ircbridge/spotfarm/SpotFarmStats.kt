package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.loot.LootScope
import de.xclipsen.ircbridge.loot.LootSnapshot
import de.xclipsen.ircbridge.loot.LootTracker
import org.slf4j.LoggerFactory
import java.util.Random

/** Click pacing: a random interval per click for a CPS range. Pure. */
object SpotFarmClicks {
	const val MIN_CPS = 1
	/** One click per client tick at most. */
	const val MAX_CPS = 20

	/** The CPS range from the settings: both within [MIN_CPS]..[MAX_CPS], ordered. */
	fun range(minCps: Int, maxCps: Int): IntRange {
		val low = minCps.coerceIn(MIN_CPS, MAX_CPS)
		val high = maxCps.coerceIn(MIN_CPS, MAX_CPS)
		return minOf(low, high)..maxOf(low, high)
	}

	/** Milliseconds until the next click, uniform between the intervals of the fastest and the slowest CPS. */
	fun intervalMs(minCps: Int, maxCps: Int, random: Random): Long {
		val cps = range(minCps, maxCps)
		val shortest = 1000.0 / cps.last
		val longest = 1000.0 / cps.first
		return (shortest + random.nextDouble() * (longest - shortest)).toLong().coerceAtLeast(MIN_INTERVAL_MS)
	}

	private const val MIN_INTERVAL_MS = 50L
}

/**
 * The farm bot's statistics: its runs and kills go to the shared loot layer ([LootTracker], source
 * [LootTracker.DEFAULT_SOURCE]), which also counts coins and drops, values them with the shared price cache and keeps the
 * session, per-spot and lifetime tallies per account. Nothing is tallied here.
 */
object SpotFarmStats {
	private val LOGGER = LoggerFactory.getLogger("xclipsen_mod/spotfarm")

	/** Drop rows a HUD snapshot lists at most. */
	const val MAX_DROPS = 8

	/** A run starts farming [spotName] ([spotId]). */
	fun onRunStart(spotId: String, spotName: String) {
		if (!LootTracker.start(LootTracker.DEFAULT_SOURCE, spotId, spotName)) {
			LOGGER.warn("[SpotFarm] loot tracking did not start for spot {} (a run still counts or the spot id is unusable)", spotName)
		}
	}

	fun onRunStop() = LootTracker.stop()

	/** A kill of a mob of rule [label] was confirmed. */
	fun onKill(label: String) {
		LootTracker.countKill(label)
	}

	/** What a HUD shows of [scope], valued at the Sell Offer or Instant Sell side. */
	fun snapshot(scope: LootScope, sellOffer: Boolean): LootSnapshot = LootTracker.snapshot(scope, sellOffer, MAX_DROPS)

	/** While a run counts and for a while after its stop. */
	fun hudVisible(): Boolean = LootTracker.hudVisible()

	/** `/xclipsen spotfarm stats reset session|spot|lifetime` (spot and lifetime only after a confirmation). */
	fun reset(scope: LootScope) = LootTracker.reset(scope)
}
