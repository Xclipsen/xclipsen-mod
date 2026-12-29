package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.WarpCells
import de.xclipsen.ircbridge.automation.travel.EtherwarpStep
import de.xclipsen.ircbridge.automation.travel.TravelState
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos

/**
 * An etherwarp onto the block a recipe names ([SoulStep.Etherwarp]), from right where the feet are: where the traveler makes none, as
 * beside a fire, or off a ladder on which the sneak key holds the body. It crouches from the first tick on and waits for the mana; the
 * aim and the click are [EtherwarpStep]'s. Each is tried once: a second round is [SoulRun]'s. Client thread.
 */
internal class SoulWarp(log: (String) -> Unit) {
	// It may start in a ladder's own cell.
	private val step = EtherwarpStep(pastLadders = true, log = log)
	private var onto: BlockPos? = null

	/** How far it is; null: none is under way or was the last thing done. */
	var trip: SoulBody.Trip? = null
		private set
	var problem = ""
		private set

	/** It ended with a teleport that cannot have been its own: one for the failsafe. */
	var isForeign = false
		private set
	private var waited = 0
	private var landTick = NEVER
	private var landedClickTick = -1L

	/** A jump at [tick] is this warp's, also a late one once it was given up. */
	fun ownTeleport(tick: Long): Boolean = !isForeign &&
		(step.isLanding || tick - landTick <= TravelState.OWN_TELEPORT_GRACE_TICKS || step.teleportsSinceClick <= 1 && TravelState.lateWarp(tick, step.clickTick, landedClickTick))

	fun onMessage(text: String) = step.onMessage(text)

	fun begin(onto: BlockPos) {
		this.onto = onto
		trip = SoulBody.Trip.RUNNING
		problem = ""
		isForeign = false
		waited = 0
		AutomationInput.sneak = true
	}

	fun tick(client: Minecraft, player: LocalPlayer, cells: WarpCells, tick: Long) {
		if (trip != SoulBody.Trip.RUNNING) return
		if (!step.isActive) return click(player, cells)
		when (val result = step.tick(client)) {
			EtherwarpStep.Result.Running -> Unit
			is EtherwarpStep.Result.Landed -> {
				landTick = tick
				landedClickTick = step.clickTick
				step.finish()
				trip = SoulBody.Trip.ARRIVED
			}
			is EtherwarpStep.Result.Failed -> {
				isForeign = result.surprise
				fail(result.reason)
			}
		}
	}

	/** Once nothing speaks against it any more. */
	private fun click(player: LocalPlayer, cells: WarpCells) {
		val onto = onto ?: return
		val aotv = AotvItems.findAotv(player)?.takeIf { it.etherwarp } ?: return fail("no Aspect of the Void with Etherwarp in the hotbar")
		val landing = EtherwarpRays.etherwarpLanding(cells, onto.asLong())
		when {
			landing == EtherwarpRays.NONE -> fail("no room to etherwarp onto ${onto.toShortString()}")
			AotvMana.affords(aotv.etherwarpManaCost) -> step.begin(aotv.slot, onto.asLong(), landing, aotv.etherwarpRange)
			++waited > MANA_TICKS -> fail("not enough mana to etherwarp")
		}
	}

	private fun fail(reason: String) {
		stop()
		problem = reason
		trip = SoulBody.Trip.FAILED
	}

	/** Sneak and the camera are let go, and it is over. */
	fun stop() {
		if (trip == null) return
		if (step.isActive) step.finish() else AutomationInput.sneak = false
		trip = null
	}

	private companion object {
		const val NEVER = Long.MIN_VALUE / 2

		/** Half a minute: the base regeneration brings the mana of one back in less. */
		const val MANA_TICKS = 600
	}
}
