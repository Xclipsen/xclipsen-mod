package de.xclipsen.ircbridge.automation

import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult

/**
 * No entity interact for automated AOTV clicks: while [AutomationInput] is active (Hideonleaf macro, etherwarp waypoint
 * assist) and the AOTV is in the main hand, a use click ignores entities under the crosshair. Vanilla would send an
 * entity interact instead of using the AOTV whenever a player, NPC or armor stand is under the crosshair, also when the
 * player stands inside one, and the teleport never happens. The click then uses the block-only pick, as if the crosshair
 * were not on the entity: the same packets as a click past it, nothing extra.
 */
internal object AotvNoInteract {
	private var swapped = false
	private var saved: HitResult? = null

	/** Whether a use click of [player] skips entities right now. */
	fun active(player: LocalPlayer?): Boolean =
		AutomationInput.active && player != null && AotvItems.transmits(player.mainHandItem)

	/** The crosshair result a use click of [player] acts on: [hit], or the block-only pick for an entity hit. */
	fun effectiveHit(hit: HitResult?, player: LocalPlayer?): HitResult? {
		if (hit !is EntityHitResult || !active(player)) return hit
		return blockPick(player!!)
	}

	/** `Minecraft.startUseItem` head: swaps an entity hit for the block-only pick for this click. */
	fun beforeUse(client: Minecraft) {
		val player = client.player
		val hit = client.hitResult
		if (hit !is EntityHitResult || !active(player)) return
		saved = hit
		swapped = true
		client.hitResult = blockPick(player!!)
		AutomationDebug.throttled("aotvNoInteract") { "USE with AOTV: ignoring ${hit.entity.type.toShortString()} ${hit.entity.id} under the crosshair" }
	}

	/** `Minecraft.startUseItem` return: puts the real crosshair result back. */
	fun afterUse(client: Minecraft) {
		if (!swapped) return
		swapped = false
		client.hitResult = saved
		saved = null
	}

	private fun blockPick(player: LocalPlayer): HitResult = player.pick(player.blockInteractionRange(), 1.0f, false)
}
