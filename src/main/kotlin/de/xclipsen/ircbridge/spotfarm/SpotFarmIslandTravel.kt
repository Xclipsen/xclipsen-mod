package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.IslandType
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer

/**
 * Island changes of the farm bot: `/warp <island>` to the spot's island and lobby hops. STUB until the coordinator
 * generalizes the Hideonleaf bot's warp and hop logic (its Galatea trip, hop states and transfer cooldown) behind this
 * API: [warpToIsland] and [hopLobby] refuse with [NOT_WIRED], so a bot started on another island does not start, and a
 * crowded area only logs. Call sites in [SpotFarmBot]: the start on another island and an island change while running
 * (Auto Warp to Spot Island) and the crowded-area hop (Lobby Hopping); [tick] every client tick while [busy].
 */
internal class SpotFarmIslandTravel {
	/** True while a warp or hop runs (its world change and loading screens are expected). */
	var busy: Boolean = false
		private set

	/** Why the last request was refused or failed; empty otherwise. */
	var failure: String = ""
		private set

	/** Sends the player to [island]; false (with a [failure]) when it cannot. */
	@Suppress("UNUSED_PARAMETER")
	fun warpToIsland(island: IslandType): Boolean {
		failure = NOT_WIRED
		return false
	}

	/** Changes to another lobby of the current island; false (with a [failure]) when it cannot. */
	@Suppress("UNUSED_PARAMETER")
	fun hopLobby(reason: String): Boolean {
		failure = NOT_WIRED
		return false
	}

	/** Advances a running warp or hop by one client tick. */
	@Suppress("UNUSED_PARAMETER")
	fun tick(client: Minecraft, player: LocalPlayer?) = Unit

	fun cancel() {
		busy = false
	}

	companion object {
		const val NOT_WIRED = "island travel not wired yet"
	}
}

/** When the bot farms, warps or waits, and when a crowded area calls for a lobby hop. Pure. */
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
