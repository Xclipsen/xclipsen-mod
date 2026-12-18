package de.xclipsen.testmod

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.AutomationControl
import de.xclipsen.ircbridge.automation.AutomationDebug
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.MovementInput
import de.xclipsen.ircbridge.automation.travel.TravelTrip
import de.xclipsen.ircbridge.automation.travel.WalkProfile
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory

/**
 * The shared travel layer driven directly, the way a bot without travel states of its own uses it
 * (docs/travel-planner.md, "Using the travel layer from another bot"): one [TravelTrip], the inputs owned while a trip
 * runs and released after it. Its trace goes to the client log as `[Travel] ...` lines, so the report finds the
 * `PLAN#` lines of every trip.
 */
internal class TravelTripDriver : TravelDriver {
	private val trip = TravelTrip(Trace)
	private var owning = false
	private var started = false

	private val owner = object : AutomationControl.Owner {
		override val displayName = "AutoTest travel"

		override fun locksMouse(): Boolean = owning

		override fun onFrame() {
			if (!owning) return
			val player = Minecraft.getInstance().player ?: return
			HumanRotation.onFrame(player)
		}

		override fun overrideIsDown(mapping: KeyMapping): Int = MovementInput.overrideIsDown(mapping)

		override fun yieldTo(reason: String) = cancel(reason)
	}

	override fun start(client: Minecraft, player: LocalPlayer, target: Vec3, radius: Double, allowTeleports: Boolean, label: String): String? {
		if (!owning) {
			if (!AutomationControl.acquire(owner)) return "the inputs belong to the ${AutomationControl.owner?.displayName}"
			MovementInput.activate()
			HumanRotation.speedFactor = trip.options.lookSpeed
			owning = true
		}
		if (!started) {
			trip.reset("start")
			// The travel layer as the farm bot drives it: the follow profile (unless the run asks for the careful one).
			trip.options = TravelTrip.Options(walkProfile = AutoTestWalk.profile(WalkProfile.FOLLOW))
			Trace.write("walk profile ${trip.options.walkProfile}")
			started = true
		}
		return if (trip.goTo(player, target.x, target.y, target.z, radius, allowTeleports, label)) null else "goTo refused the trip"
	}

	/** Every client tick of the scenario, also between trips: the trip fills the shared world snapshot. */
	override fun tick(client: Minecraft, player: LocalPlayer) {
		val status = trip.tick(client, player)
		if (owning && status != TravelTrip.Status.RUNNING) release()
	}

	override fun cancel(reason: String) {
		trip.cancel(reason)
		release()
	}

	override val active: Boolean get() = trip.active

	override val failure: String? get() = trip.failure.takeIf { it.isNotBlank() }

	override val status: String get() = trip.statusLine()

	private fun release() {
		if (!owning) return
		owning = false
		MovementInput.deactivate()
		HumanRotation.clear()
		HumanRotation.speedFactor = 1.0
		AutomationControl.release(owner)
	}

	private object Trace : AutomationDebug.Sink {
		private val LOGGER = LoggerFactory.getLogger("xclipsen_testmod/travel")
		private val lastTick = HashMap<String, Long>()
		private val lastText = HashMap<String, String>()

		override val enabled: Boolean = true

		override fun write(message: String) {
			LOGGER.info("[Travel] {}", message)
		}

		override fun writeThrottled(key: String, interval: Int, text: String) {
			if (lastText[key] == text || !isDue(key, interval)) return
			lastTick[key] = HotbarSwapGuard.currentTick()
			lastText[key] = text
			write(text)
		}

		override fun isDue(key: String, interval: Int): Boolean {
			val last = lastTick[key] ?: return true
			return HotbarSwapGuard.currentTick() - last >= interval
		}

		override fun isChanged(key: String, value: String): Boolean = lastText.put(key, value) != value
	}
}
