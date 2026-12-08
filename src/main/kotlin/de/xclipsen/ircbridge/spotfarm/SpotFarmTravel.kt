package de.xclipsen.ircbridge.spotfarm

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer

/**
 * The farm bot's only way to move (docs/spot-farming.md, "Contracts"): trips of the travel layer (walking, jumping and,
 * with [goTo]'s `allowTeleports`, the AOTV/AOTE teleport edges) and the direct chase of a close target ([chase]).
 * STUB until the travel layer (`automation/travel`) is wired in: [goTo] refuses every trip with [NOT_WIRED] and [chase]
 * holds no keys, so the bot only fights mobs that come into attack range. The coordinator replaces the bodies with the
 * adapter to the travel layer; the API stays as it is.
 *
 * Call sites in [SpotFarmBot]:
 * - the trip back to the farm area (`TRAVEL_TO_SPOT`; goal: the centre of the nearest box, radius: half its shorter
 *   edge; teleports when Teleport Shortcuts is on and an AOTV/AOTE is in the hotbar),
 * - the approach to a target out of attack range (`APPROACH`; goal: the mob, radius: the attack range minus a margin;
 *   teleports only for a target at least the Min Teleport Distance away, on another level or behind an obstacle). A
 *   new plan is requested only when the target moved more than [SpotFarmMovement.REPLAN_DISTANCE] from the running
 *   plan's goal or the plan ended, at most once per [SpotFarmMovement.REPLAN_INTERVAL_MS],
 * - the direct chase ([chase]) of a target within [SpotFarmMovement.DIRECT_CHASE_DISTANCE] in a straight line, no plan,
 * - [tick] every client tick while [active]; [cancel] (and [releaseChase]) on every state change away from a trip, on
 *   pauses and on stop.
 * Every trip carries the Mana Reserve setting for the plan request's `manaReserve`. After a trip the bot selects its
 * weapon slot again (a genuine hotbar key press) before the first hit.
 *
 * It also works without the farm bot: the simulation's travel scenario calls [goTo] and then [tick] every client tick
 * and reads [active], [status] and [failure] (`AutoTestHooks.TRAVEL_CLASS`, found by reflection: an object with a
 * seven-argument [goTo]). It registers no tick callback of its own; its owner (the farm bot or the simulation) ticks
 * it, so it never ticks twice. While a trip runs it owns the movement inputs, taking them in [goTo] without relying on
 * a running farm bot, and releases them on arrival, failure and [cancel].
 */
object SpotFarmTravel {
	enum class Status { IDLE, RUNNING, ARRIVED, FAILED }

	var status: Status = Status.IDLE
		private set

	/** Why the last trip failed; empty otherwise. */
	var failure: String = ""
		private set

	/** True while a trip runs (the travel layer drives the movement keys and the camera). */
	val active: Boolean
		get() = status == Status.RUNNING

	/** True while [chase] holds movement keys. */
	var chasing: Boolean = false
		private set

	/**
	 * Starts a trip to within [radius] of (x, y, z): true while under way, false (and [status] FAILED with the reason in
	 * [failure]) when it cannot start. [allowTeleports] lets the planner use the AOTV/AOTE teleport edges (it still
	 * decides by time whether one pays off); [manaReserve] is the mana the trip must leave for the weapon's ability (the
	 * plan request's `manaReserve`).
	 */
	@JvmOverloads
	@Suppress("UNUSED_PARAMETER")
	fun goTo(player: LocalPlayer, x: Double, y: Double, z: Double, radius: Double, allowTeleports: Boolean, label: String, manaReserve: Int = 0): Boolean {
		releaseChase()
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

	/**
	 * Direct chase without a plan: holds [keys] for this tick (the bot turns the camera toward the target itself). STUB:
	 * the coordinator wires this to the travel layer's movement input (`automation/travel/MovementInput`: forward, left,
	 * right, jump, sprint, held while the bot owns the inputs); false until then, and the bot plans the approach instead.
	 */
	@Suppress("UNUSED_PARAMETER")
	fun chase(keys: SpotFarmMovement.ChaseKeys): Boolean = false

	/** Releases the keys [chase] holds. */
	fun releaseChase() {
		chasing = false
	}

	const val NOT_WIRED = "travel layer not wired yet"
}
