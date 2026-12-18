package de.xclipsen.ircbridge.spotfarm

import de.xclipsen.ircbridge.automation.AutomationControl
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.MovementInput
import de.xclipsen.ircbridge.automation.travel.TravelTrip
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer

/**
 * The farm bot's movement (docs/spot-farming.md, "Contracts"): a thin wrapper over the travel layer's [TravelTrip]
 * (walking, jumping and, with `allowTeleports`, the etherwarps and instant transmissions of the AOTV in the hotbar),
 * plus the direct chase of a close target ([chase]) on the shared [MovementInput]. Traces go to [SpotFarmTrace].
 *
 * The farm bot holds the inputs for its whole run ([SpotFarmBot] acquires [AutomationControl] and activates
 * [MovementInput]), sets [options] per kind of trip and calls [tick] every client tick while it runs, also between
 * trips. It also works without the farm bot: the simulation's travel scenario calls [goTo] and then [tick] every
 * client tick and reads [active], [status] and [failure] (`AutoTestHooks.TRAVEL_CLASS`, found by reflection: an object
 * with a seven-argument [goTo]). A trip that starts while nobody holds the inputs takes them itself and releases them
 * on arrival, failure, [cancel] and [reset]. There is no tick callback of its own: the owner ticks it, so it never
 * ticks twice.
 */
internal object SpotFarmTravel {
	private val trip = TravelTrip(SpotFarmTrace)

	/** How the trips plan; read for every plan request. The farm bot sets them per kind of trip. */
	var options: TravelTrip.Options
		get() = trip.options
		set(value) {
			trip.options = value
		}

	val status: TravelTrip.Status
		get() = trip.status

	/** Why the last trip failed; empty otherwise. */
	val failure: String
		get() = trip.failure

	/** True while a trip runs (the travel layer drives the movement keys and the camera). */
	val active: Boolean
		get() = trip.active

	/** Teleport clicks of the current (or last) trip. */
	val teleports: Int
		get() = trip.teleports

	/** True while [chase] holds movement keys. */
	var chasing = false
		private set

	/** True while a trip holds the inputs itself, without a running farm bot (the simulation's travel scenario). */
	private var ownsInputs = false

	private val tripOwner = object : AutomationControl.Owner {
		override val displayName = "Spot Farming trip"

		override fun locksMouse(): Boolean = ownsInputs

		override fun onFrame() {
			if (!ownsInputs) return
			val player = Minecraft.getInstance().player ?: return
			HumanRotation.onFrame(player)
		}

		override fun overrideIsDown(mapping: KeyMapping): Int = MovementInput.overrideIsDown(mapping)

		override fun yieldTo(reason: String) = cancel(reason)
	}

	/**
	 * Goes to within [radius] blocks of (x, y, z) (feet), or retargets the running trip: cheap to call every tick with a
	 * moving goal ([TravelTrip.goTo]). [allowTeleports] lets the planner use the AOTV's teleports, which it takes only
	 * when they pay off. False when the trip cannot start: an invalid goal, or another bot drives the player.
	 */
	fun goTo(player: LocalPlayer, x: Double, y: Double, z: Double, radius: Double, allowTeleports: Boolean, label: String): Boolean {
		releaseChase()
		if (!holdInputs()) return false
		if (trip.goTo(player, x, y, z, radius, allowTeleports, label)) return true
		releaseInputs()
		return false
	}

	/** One client tick of the trip (and of the shared world snapshot around the player); returns its status. */
	fun tick(client: Minecraft, player: LocalPlayer): TravelTrip.Status {
		val wasActive = trip.active
		val result = trip.tick(client, player)
		// A trip that follows a mob leaves its keys down on arrival: they are the bot's now, like a chase's.
		if (wasActive && result == TravelTrip.Status.ARRIVED && !ownsInputs && moving()) {
			chasing = true
		}
		if (result != TravelTrip.Status.RUNNING) releaseInputs()
		return result
	}

	/** Ends the running trip and the direct chase: route, plan request, keys and camera target are dropped. */
	fun cancel(reason: String) {
		releaseChase()
		trip.cancel(reason)
		releaseInputs()
	}

	/**
	 * Ends the running trip and hands its movement to the bot ([TravelTrip.cancel] with handOver): the keys stay down and
	 * count as the bot's chase ([chasing]) until it sets or releases them ([chase], [releaseChase]); the camera keeps its
	 * pursuit. Without a farm bot holding the inputs this is [cancel].
	 */
	fun handOver(reason: String) {
		if (ownsInputs) {
			cancel(reason)
			return
		}
		val moving = moving()
		trip.cancel(reason, handOver = true)
		chasing = chasing || moving
	}

	/** [cancel], and forgets edge bans and the shared world snapshot: bot start and stop, world change. */
	fun reset(reason: String) {
		releaseChase()
		trip.reset(reason)
		releaseInputs()
	}

	/** Draws the running route from the world render callback (cached geometry only). */
	fun render(context: LevelRenderContext) = trip.render(context)

	fun statusLine(): String = trip.statusLine() + if (chasing) ", chasing" else ""

	/**
	 * Direct chase without a plan: holds [keys] for this tick (the bot turns the camera toward the target itself). False
	 * while a trip runs or nobody activated the movement input, and the bot plans the approach instead.
	 */
	fun chase(keys: SpotFarmMovement.ChaseKeys): Boolean {
		if (trip.active || !MovementInput.active) return false
		MovementInput.forward = keys.forward
		MovementInput.left = keys.left
		MovementInput.right = keys.right
		MovementInput.sprint = keys.sprint
		MovementInput.jump = keys.jump
		MovementInput.back = keys.back
		MovementInput.sneak = keys.sneak
		chasing = !keys.none
		return true
	}

	private fun moving(): Boolean = MovementInput.forward || MovementInput.left || MovementInput.right || MovementInput.back

	/** Releases the keys [chase] holds. */
	fun releaseChase() {
		if (!chasing) return
		chasing = false
		MovementInput.releaseMovement()
	}

	/** The running farm bot holds the inputs; without it the trip takes them while no other bot drives the player. */
	private fun holdInputs(): Boolean {
		if (ownsInputs || SpotFarmBot.isRunning) return true
		if (!AutomationControl.acquire(tripOwner)) return false
		MovementInput.activate()
		HumanRotation.speedFactor = trip.options.lookSpeed
		ownsInputs = true
		return true
	}

	private fun releaseInputs() {
		if (!ownsInputs) return
		ownsInputs = false
		MovementInput.deactivate()
		AutomationControl.release(tripOwner)
		HumanRotation.clear()
		HumanRotation.speedFactor = 1.0
	}
}
