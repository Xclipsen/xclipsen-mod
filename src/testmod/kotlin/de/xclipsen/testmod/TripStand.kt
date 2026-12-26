package de.xclipsen.testmod

import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.travel.Bobber
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import java.util.Locale
import kotlin.math.hypot

/**
 * What a fishing module does once a trip with `stand=` has brought it to its cell: it looks down towards [yaw], casts once and stays,
 * while the walker holds the body there and takes it up for air. Client thread only.
 */
internal class TripStand(private val yaw: Float, private val log: (kind: String, text: String) -> Unit) {
	private var ticks = 0
	private var held = 0
	private var lowestAir = Int.MAX_VALUE
	private var castAt = -1

	/** Every tick, [stands]: the walker has arrived. True once it is over. */
	fun tick(client: Minecraft, player: LocalPlayer, stands: Boolean): Boolean {
		ticks++
		lowestAir = minOf(lowestAir, player.airSupply)
		if (stands) {
			if (player.onGround()) held++
			HumanRotation.follow(player, yaw, Bobber.DOWN)
			if (castAt < 0 && AutomationInput.selectHotbar(player, ROD_SLOT) && HumanRotation.isSettled(player) && ticks > CAST_AFTER) {
				client.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
				castAt = ticks
			}
		}
		if (castAt >= 0 && ticks == castAt + REST_TICKS) {
			val hook = player.fishing
			log(
				"BOBBER",
				if (hook == null) "ahead=-1"
				else "ahead=%.2f over=%.2f speed=%.3f at=%.2f,%.2f,%.2f".format(
					Locale.ROOT, hypot(hook.x - player.x, hook.z - player.z), hook.y - player.eyeY, hook.deltaMovement.length(), hook.x, hook.y, hook.z,
				),
			)
			AutoTest.screenshot(client)
		}
		if (ticks < STAY_TICKS) return false
		log("STOOD", "held=%.0f air=%d at=%.2f,%.2f,%.2f".format(Locale.ROOT, 100.0 * held / ticks, lowestAir, player.x, player.y, player.z))
		return true
	}

	companion object {
		private const val ROD_SLOT = 7
		private const val CAST_AFTER = 20
		/** The bobber has long come up by then, and the first breath is not over yet. */
		private const val REST_TICKS = 100
		/** Long enough to go up for air once and down again. */
		private const val STAY_TICKS = 500

		/** Server thread. */
		fun giveRod(player: ServerPlayer) = player.inventory.setItem(ROD_SLOT, ItemStack(Items.FISHING_ROD))
	}
}
