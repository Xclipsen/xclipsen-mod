package de.xclipsen.ircbridge.mobkill

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.SkyBlockItemIds
import de.xclipsen.ircbridge.automation.AotvMana
import de.xclipsen.ircbridge.automation.AutomationInput
import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.automation.WarpBlocks
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.Entity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.EntityHitResult
import kotlin.random.Random

/**
 * Uses the heal item (a right click on the hotbar slot the player chose) once the health is low, and tells when that cannot be done
 * now. The health is the vanilla bar's share, which Hypixel scales to its own and shows as it is in the Rift.
 */
internal class MobHealer {
	enum class State {
		/** Enough health, or no heal item is set. */
		FINE,

		/** At it: the hands are the healer's. */
		BUSY,

		/** Not enough mana for the item. */
		NO_MANA,

		/** The slot is empty or holds something else than at the start. */
		NO_ITEM,

		/** Used [MAX_USES] times without any effect, or somebody has been in the way of the click for [TAKEN_TICKS]. */
		USELESS,
	}

	private var itemId = ""
	private var usedTick = -1L
	private var healthBefore = 0f
	private var uses = 0
	private var emptyUntil = 0L

	/** Since when somebody under the crosshair would take the click, or -1. */
	private var takenSince = -1L

	/** Since when a block under the crosshair would take the click, and the last tick it did. */
	private var blockedSince = -1L
	private var blockedTick = -1L
	var healed = 0
		private set

	/** The mana one use takes, 0 without a heal item. */
	var cost = 0
		private set

	/** [slot] 0..8, or -1 for none. */
	fun start(player: LocalPlayer, slot: Int) {
		itemId = if (slot < 0) "" else SkyBlockItemIds.of(player.inventory.getItem(slot))
		cost = if (slot < 0) 0 else manaCost(player.inventory.getItem(slot))
		usedTick = -1L
		uses = 0
		emptyUntil = 0L
		takenSince = -1L
		blockedSince = -1L
		blockedTick = -1L
		healed = 0
	}

	/** The server says that there is not enough mana: that click was no use of the item. */
	fun onNoMana() {
		if (usedTick < 0) return
		emptyUntil = HotbarSwapGuard.currentTick() + REFILL_TICKS
		uses--
		usedTick = -1L
	}

	/** [taker] says of an entity under the crosshair why the click must not go to it, or null. */
	fun tick(client: Minecraft, player: LocalPlayer, slot: Int, below: Double, taker: (Entity) -> String? = { null }): State {
		val tick = HotbarSwapGuard.currentTick()
		if (usedTick >= 0) {
			if (player.health > healthBefore) {
				usedTick = -1L
				uses = 0
				healed++
			} else {
				if (AutomationInput.lastDroppedUseClickTick == usedTick) uses-- else if (tick - usedTick < ANSWER_TICKS) return State.BUSY
				usedTick = -1L
			}
		}
		if (slot < 0 || player.health > player.maxHealth * below || player.health >= player.maxHealth) {
			uses = 0
			takenSince = -1L
			return State.FINE
		}
		val stack = player.inventory.getItem(slot)
		if (stack.isEmpty || SkyBlockItemIds.of(stack) != itemId) return State.NO_ITEM
		val mana = AotvMana.currentMana()
		if (tick < emptyUntil || mana in 0 until manaCost(stack)) return State.NO_MANA
		if (uses >= MAX_USES) return State.USELESS
		if (!AutomationInput.selectHotbar(player, slot) || !AutomationInput.canClickThisTick()) return State.BUSY
		val level = client.level ?: return State.BUSY
		val look = player.lookAngle
		if (EtherwarpRays.interactableInUseReach(EtherwarpRays.levelCells(level), player.x, player.eyeY, player.z, look.x, look.y, look.z)) {
			// A chest or door takes the click. Nothing else turns the camera while the bot rests, so it looks elsewhere.
			if (blockedSince < 0 || blockedTick < tick - 1) blockedSince = tick
			blockedTick = tick
			if (tick - blockedSince > LOOK_AWAY_TICKS && !HumanRotation.isActive) {
				blockedSince = tick
				val side = if (Random.nextBoolean()) 1 else -1
				HumanRotation.setTarget(player, player.yRot + side * Random.nextInt(60, 110), Random.nextInt(-12, 4).toFloat(), slack = HumanRotation.LOOK_SLACK)
			}
			return State.BUSY
		}
		blockedSince = -1L
		if ((client.hitResult as? EntityHitResult)?.entity?.let(taker) != null) {
			if (takenSince < 0) takenSince = tick
			return if (tick - takenSince > TAKEN_TICKS) State.USELESS else State.BUSY
		}
		takenSince = -1L
		if (AutomationInput.clickUse(client) { fresh -> (fresh as? EntityHitResult)?.entity?.let(taker) ?: WarpBlocks.useClickTaker(client.level, fresh) }) {
			usedTick = tick
			healthBefore = player.health
			uses++
		}
		return State.BUSY
	}

	companion object {
		/** What the Healing Melon takes, for items that name no cost. */
		const val DEFAULT_MANA = 50
		private const val MAX_USES = 4
		private const val ANSWER_TICKS = 25L
		private const val TAKEN_TICKS = 100L
		private const val LOOK_AWAY_TICKS = 12L
		private const val REFILL_TICKS = 100L
		private val MANA_COST = Regex("Mana Cost: ([\\d,]+)")

		fun manaCost(stack: ItemStack): Int = stack.get(DataComponents.LORE)?.lines()?.firstNotNullOfOrNull { manaIn(it.string) } ?: DEFAULT_MANA

		/** The mana a line of an item's text names, or null. */
		fun manaIn(line: String): Int? = MANA_COST.find(ChatFormatting.stripFormatting(line).orEmpty())?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
	}
}
