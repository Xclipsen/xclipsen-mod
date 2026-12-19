package de.xclipsen.ircbridge.automation

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack

/** Aspect of the Void / End detection from SkyBlock item data. */
internal object AotvItems {
	const val ETHERWARP_BASE_RANGE = 57.0

	/** Whether [stack] is an Aspect of the Void / End (its use click teleports). */
	fun isAotv(stack: ItemStack): Boolean {
		val id = stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getString("id")?.orElse("")?.trim() ?: return false
		return id == "ASPECT_OF_THE_VOID" || id == "ASPECT_OF_THE_END"
	}

	/** Whether [stack] is an AOTV/AOTE with Etherwarp merged. */
	fun hasEtherwarp(stack: ItemStack): Boolean =
		isAotv(stack) && stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getInt("ethermerge")?.orElse(0) == 1

	/** Tuned Transmission level; no upper cap, the server uses the item's real value. */
	fun tunedTransmission(stack: ItemStack): Int =
		stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getInt("tuned_transmission")?.orElse(0)?.coerceAtLeast(0) ?: 0

	fun etherwarpRange(stack: ItemStack): Double = ETHERWARP_BASE_RANGE + tunedTransmission(stack)

	/** Hotbar slot (0..8) of an AOTV/AOTE, the first one with Etherwarp merged, else the first one; -1 when none. */
	fun findAotvSlot(player: LocalPlayer): Int {
		var first = -1
		for (slot in 0 until 9) {
			val stack = player.inventory.getItem(slot)
			if (!isAotv(stack)) continue
			if (hasEtherwarp(stack)) return slot
			if (first < 0) first = slot
		}
		return first
	}

	/** Hotbar slot (0..8) of an AOTV/AOTE with Etherwarp merged, preferring the held one; -1 when none. */
	fun findEtherwarpSlot(player: LocalPlayer): Int {
		val held = player.inventory.selectedSlot
		if (held in 0 until 9 && hasEtherwarp(player.inventory.getItem(held))) return held
		for (slot in 0 until 9) {
			if (hasEtherwarp(player.inventory.getItem(slot))) return slot
		}
		return -1
	}
}
