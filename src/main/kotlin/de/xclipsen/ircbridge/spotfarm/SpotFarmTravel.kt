package de.xclipsen.ircbridge.spotfarm

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer

/**
 * The farm bot's only way to move (docs/spot-farming.md, "Contracts"): walking, jumping and teleports to a point within
 * [radius]. STUB until the travel layer (`automation/travel`) is wired in: [goTo] refuses every trip with
 * [NOT_WIRED], so the bot only fights mobs that come into attack range. The coordinator replaces the body with the
 * adapter to the travel layer; the API stays as it is.
 *
 * Call sites in [SpotFarmBot]: the trip back to the farm area (`TRAVEL_TO_SPOT`, goal: the centre of the nearest box,
 * radius: half its shorter edge) and the approach to a target out of attack range (`APPROACH`, goal: the mob, radius:
 * the attack range minus a margin), both with `allowTeleports` = the Teleports setting; [tick] every client tick while
 * [active]; [cancel] on every state change away from a trip, on pauses and on stop.
 */
internal class SpotFarmTravel {
	enum class Status { IDLE, RUNNING, ARRIVED, FAILED }

	var status: Status = Status.IDLE
		private set

	/** Why the last trip failed; empty otherwise. */
	var failure: String = ""
		private set

	/** True while a trip runs (the travel layer drives the movement keys and the camera). */
	val active: Boolean
		get() = status == Status.RUNNING

	/** Starts a trip to within [radius] of (x, y, z); false (and [status] FAILED with a [failure]) when it cannot start. */
	@Suppress("UNUSED_PARAMETER")
	fun goTo(player: LocalPlayer, x: Double, y: Double, z: Double, radius: Double, allowTeleports: Boolean, label: String): Boolean {
		status = Status.FAILED
		failure = NOT_WIRED
		return false
	}

	/** Advances a running trip by one client tick and returns its status. */
	@Suppress("UNUSED_PARAMETER")
	fun tick(client: Minecraft, player: LocalPlayer): Status = status

	/** Stops a running trip and releases its keys. */
	@Suppress("UNUSED_PARAMETER")
	fun cancel(reason: String) {
		status = Status.IDLE
		failure = ""
	}

	companion object {
		const val NOT_WIRED = "travel layer not wired yet"
	}
}
