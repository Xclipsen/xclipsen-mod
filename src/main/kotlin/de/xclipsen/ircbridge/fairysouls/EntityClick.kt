package de.xclipsen.ircbridge.fairysouls

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.AotvItems
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.Entity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.HitResult

/**
 * Turns to an entity and right-clicks it with vanilla's own click ([AutomationInput]), only with it under the crosshair and
 * within reach, and with an item that does nothing itself. Client thread.
 */
internal object EntityClick {
	/** The hotbar slot the player held at the start of the run. */
	private var startSlot = 0
	private var clickTick = -1L

	/** Ticks since the last click. */
	val ticksSince: Long get() = HotbarSwapGuard.currentTick() - clickTick

	/** The last click never went out: something came in front at the last moment. */
	val isDropped: Boolean get() = clickTick >= 0 && AutomationInput.lastDroppedUseClickTick == clickTick

	fun reset(player: LocalPlayer) {
		startSlot = player.inventory.selectedSlot
		clickTick = -1
	}

	/** Once a tick until the click goes out. */
	fun tick(client: Minecraft, entity: Entity): SoulBody.Click {
		val player = client.player ?: return SoulBody.Click.NOT_YET
		val level = client.level ?: return SoulBody.Click.NOT_YET
		if (!AutomationInput.selectHotbar(player, clickSlot(player))) return SoulBody.Click.NOT_YET
		val hit = client.hitResult
		if (HumanRotation.isSettledPrecise(player) && hit is EntityHitResult && hit.entity === entity) {
			if (client.gui.screen() != null || !AutomationInput.canClickThisTick() || isTooFar(hit, player)) return SoulBody.Click.NOT_YET
			val sent = AutomationInput.clickUse(client) { fresh -> if (fresh is EntityHitResult && fresh.entity === entity && !isTooFar(fresh, player)) null else "not on the target" }
			if (!sent) return SoulBody.Click.NOT_YET
			clickTick = HotbarSwapGuard.currentTick()
			return SoulBody.Click.SENT
		}
		if (HumanRotation.isPrecise && !HumanRotation.isSettledPrecise(player)) return SoulBody.Click.NOT_YET
		val at = SoulStands.aim(sight(level, player), player.eyePosition, entity.boundingBox) ?: return SoulBody.Click.NO_SIGHT
		val rotation = EtherwarpRays.rotationTo(player.x, player.eyeY, player.z, at.x, at.y, at.z)
		HumanRotation.setTarget(player, rotation[0], rotation[1], durationMs = AIM_MS)
		return SoulBody.Click.NOT_YET
	}

	/** As the game picks the block under the crosshair. */
	fun sight(level: ClientLevel, player: LocalPlayer) = SoulSight { from, to ->
		level.clip(ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)).type == HitResult.Type.MISS
	}

	private fun isTooFar(hit: EntityHitResult, player: LocalPlayer): Boolean = hit.location.distanceToSqr(player.eyePosition) > SoulStands.REACH * SoulStands.REACH

	/**
	 * An empty hand if there is one, else what the player held at the start or anything else whose right click does nothing. An
	 * armor stand answers a click itself, so the item is not used; but the AOTV's would teleport, should that ever fail.
	 */
	private fun clickSlot(player: LocalPlayer): Int {
		val inventory = player.inventory
		val slots = listOf(inventory.selectedSlot, startSlot) + (0 until HOTBAR)
		return slots.firstOrNull { inventory.getItem(it).isEmpty }
			?: slots.firstOrNull { !hasAbility(inventory.getItem(it)) }
			?: slots.firstOrNull { !AotvItems.transmits(inventory.getItem(it)) }
			?: inventory.selectedSlot
	}

	private fun hasAbility(stack: ItemStack): Boolean =
		AotvItems.transmits(stack) || stack.get(DataComponents.LORE)?.lines()?.any { "RIGHT CLICK" in it.string } == true

	private const val HOTBAR = 9
	private val AIM_MS = 140..260
}
