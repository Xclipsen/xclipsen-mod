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
import net.minecraft.world.phys.Vec3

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
		if (!selectSlot(player)) return SoulBody.Click.NOT_YET
		val hit = client.hitResult
		if (HumanRotation.isSettledPrecise(player) && hit is EntityHitResult && hit.entity === entity) return clickOn(client, player, entity, hit)
		if (HumanRotation.isPrecise && !HumanRotation.isSettledPrecise(player)) return SoulBody.Click.NOT_YET
		val at = SoulStands.aim(sight(level, player), player.eyePosition, entity.boundingBox) ?: return SoulBody.Click.NO_SIGHT
		lookAt(player, player.eyePosition, at)
		return SoulBody.Click.NOT_YET
	}

	/** The click, with [entity] at [hit] under the crosshair and within reach; it goes out in the next tick if it still is then. */
	fun clickOn(client: Minecraft, player: LocalPlayer, entity: Entity, hit: HitResult?): SoulBody.Click {
		if (!isOn(hit, entity, player) || client.gui.screen() != null || !AutomationInput.canClickThisTick()) return SoulBody.Click.NOT_YET
		val sent = AutomationInput.clickUse(client) { fresh -> if (isOn(fresh, entity, player)) null else "not on the target" }
		if (!sent) return SoulBody.Click.NOT_YET
		clickTick = HotbarSwapGuard.currentTick()
		return SoulBody.Click.SENT
	}

	/** Turns the camera to look from [eyes] at [at]. */
	fun lookAt(player: LocalPlayer, eyes: Vec3, at: Vec3) {
		val rotation = EtherwarpRays.rotationTo(eyes.x, eyes.y, eyes.z, at.x, at.y, at.z)
		HumanRotation.setTarget(player, rotation[0], rotation[1], durationMs = AIM_MS)
	}

	/** As the game picks the block under the crosshair. */
	fun sight(level: ClientLevel, player: LocalPlayer) = SoulSight { from, to ->
		level.clip(ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)).type == HitResult.Type.MISS
	}

	private fun isOn(hit: HitResult?, entity: Entity, player: LocalPlayer): Boolean =
		hit is EntityHitResult && hit.entity === entity && hit.location.distanceToSqr(player.eyePosition) <= SoulStands.REACH * SoulStands.REACH

	/** An item that does nothing itself comes to hand; true once it is there. */
	fun selectSlot(player: LocalPlayer): Boolean = AutomationInput.selectHotbar(player, handSlot(player))

	/**
	 * An empty hand if there is one, else what the player held at the start or anything else whose clicks do nothing. An
	 * armor stand answers a click itself, so the item is not used; but the AOTV's would teleport, should that ever fail.
	 */
	fun handSlot(player: LocalPlayer): Int {
		val inventory = player.inventory
		val slots = listOf(inventory.selectedSlot, startSlot) + (0 until HOTBAR)
		return slots.firstOrNull { inventory.getItem(it).isEmpty }
			?: slots.firstOrNull { !hasAbility(inventory.getItem(it)) }
			?: slots.firstOrNull { !AotvItems.transmits(inventory.getItem(it)) }
			?: inventory.selectedSlot
	}

	fun hasAbility(stack: ItemStack): Boolean =
		AotvItems.transmits(stack) || stack.get(DataComponents.LORE)?.lines()?.any { "RIGHT CLICK" in it.string || "LEFT CLICK" in it.string } == true

	private const val HOTBAR = 9

	/** How long a turn takes. */
	val AIM_MS = 140..260
}
