package de.xclipsen.ircbridge.automation

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack

/** Aspect of the Void / End detection from SkyBlock item data, its ranges and mana costs. */
internal object AotvItems {
	const val ETHERWARP_BASE_RANGE = 57.0

	class Aotv(val slot: Int, val etherwarp: Boolean, val tuned: Int, val etherwarpManaCost: Int, val transmissionManaCost: Int) {
		val etherwarpRange: Double
			get() = ETHERWARP_BASE_RANGE + tuned
		val transmissionRange: Double
			get() = TRANSMISSION_BASE_RANGE + tuned
	}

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

	fun transmissionRange(stack: ItemStack): Double = TRANSMISSION_BASE_RANGE + tunedTransmission(stack)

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

	/** The hotbar AOTV, preferring one with Etherwarp merged. */
	fun findAotv(player: LocalPlayer): Aotv? {
		var best: Aotv? = null
		for (slot in 0 until 9) {
			val stack = player.inventory.getItem(slot)
			if (!isAotv(stack)) continue
			val etherwarp = hasEtherwarp(stack)
			val tuned = tunedTransmission(stack)
			val costs = loreManaCosts(stack)
			val candidate = Aotv(
				slot,
				etherwarp,
				tuned,
				AotvMana.learnedCost(true) ?: costs[0] ?: DEFAULT_ETHERWARP_MANA,
				AotvMana.learnedCost(false) ?: costs[1] ?: DEFAULT_TRANSMISSION_MANA,
			)
			if (best == null || (candidate.etherwarp && !best.etherwarp)) best = candidate
		}
		return best
	}

	/** [etherwarp cost, instant transmission cost] from "Mana Cost: N" lines below each ability header. */
	fun loreManaCosts(stack: ItemStack): Array<Int?> {
		val costs = arrayOfNulls<Int>(2)
		val lines = stack.get(DataComponents.LORE)?.lines() ?: return costs
		var section = -1
		for (line in lines) {
			val text = line.string
			when {
				text.contains("Ether Transmission", ignoreCase = true) -> section = 0
				text.contains("Instant Transmission", ignoreCase = true) -> section = 1
			}
			val cost = MANA_COST_PATTERN.find(text)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull() ?: continue
			if (section >= 0 && costs[section] == null) costs[section] = cost
		}
		return costs
	}

	private val MANA_COST_PATTERN = Regex("Mana Cost: ([\\d,]+)")
	private const val TRANSMISSION_BASE_RANGE = 8.0
	// Measured on Hypixel with mana-cost reductions; lore or learned drops take precedence.
	private const val DEFAULT_ETHERWARP_MANA = 81
	private const val DEFAULT_TRANSMISSION_MANA = 21
}
