package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.AutomationInput
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.tags.FluidTags

/**
 * A module that ends its run by itself, with a failsafe or at its time limit, lets go of the body wherever it is, and nobody may be
 * there to take over: in deep water that would drown it. From [begin] on it comes up and stays at the surface (client thread) until
 * the player presses a movement key or opens a screen, another module starts, or the feet stand with the head out. A run the
 * player stops lets go at once.
 */
internal object StayAfloat {
	private val traveler = Traveler()

	/** After the module has let go of everything; on land nothing comes of it. */
	fun begin() {
		if (Minecraft.getInstance().player?.let(::floats) == true) traveler.hold()
	}

	/** Every client tick, after the modules'. */
	fun onTick(client: Minecraft) {
		if (traveler.status != Traveler.Status.RUNNING) return
		val player = client.player
		if (player == null || isTakenOver(client) || !floats(player)) traveler.stop() else traveler.tick(client)
	}

	private fun isTakenOver(client: Minecraft): Boolean =
		AutomationInput.active || client.gui.screen() != null || WalkKeys.playerPressing() || AutomationInput.playerSneaking()

	/** In the water or bobbing out of it, and not standing with the head out. */
	private fun floats(player: LocalPlayer): Boolean =
		(player.isInWater || player.level().getFluidState(player.blockPosition().below()).`is`(FluidTags.WATER)) &&
			!(player.onGround() && !player.isEyeInFluid(FluidTags.WATER))
}
