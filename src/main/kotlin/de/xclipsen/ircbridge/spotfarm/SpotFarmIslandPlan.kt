package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.IslandType

/**
 * When the bot farms, warps or waits, and when a crowded area calls for a lobby hop. Pure. The warps and hops themselves
 * run in the shared [de.xclipsen.ircbridge.automation.island.IslandTrip] (docs/bot-safety.md).
 */
object SpotFarmIslandPlan {
	enum class Action {
		/** On the spot's island: farm. */
		FARM,
		/** On another island with Auto Warp on: warp there. */
		WARP,
		/** A warp or hop runs, or the island is not known yet (loading, limbo): wait. */
		WAIT,
		/** On another island with Auto Warp off: stop. */
		STOP,
	}

	/** What to do on [current] (null while unknown) for a spot on [spotIsland]. */
	fun decide(current: IslandType?, spotIsland: IslandType?, autoWarp: Boolean, travelBusy: Boolean): Action = when {
		travelBusy -> Action.WAIT
		spotIsland == null -> Action.STOP
		current == null -> Action.WAIT
		current == spotIsland -> Action.FARM
		autoWarp -> Action.WARP
		else -> Action.STOP
	}

	/**
	 * The crowded-area timer of Lobby Hopping: true once at least [threshold] other real players stood inside the farm
	 * area for [minutes] without a break. Time is passed in.
	 */
	class Crowd {
		var crowdedSinceMs = 0L
			private set

		fun observe(playersInArea: Int, nowMs: Long, threshold: Int, minutes: Int): Boolean {
			if (playersInArea < threshold.coerceAtLeast(1)) {
				crowdedSinceMs = 0L
				return false
			}
			if (crowdedSinceMs == 0L) crowdedSinceMs = nowMs
			return nowMs - crowdedSinceMs >= minutes.coerceAtLeast(1) * 60_000L
		}

		fun reset() {
			crowdedSinceMs = 0L
		}
	}
}
