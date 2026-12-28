package de.xclipsen.ircbridge.loot

import de.xclipsen.ircbridge.SkyBlockItemIds
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData

/**
 * What the player's inventory holds, counted by [SkyBlockItemIds.priceId]. Ids are cached per slot by the custom data
 * instance, so an unchanged slot never copies its NBT again. Client thread only.
 */
internal object LootInventory {
	private const val SLOT_CACHE = 64
	private val cachedData = arrayOfNulls<CustomData>(SLOT_CACHE)
	private val cachedIds = arrayOfNulls<String>(SLOT_CACHE)

	/** Per-id counts over all slots (main, hotbar, armor, offhand); stacks without a SkyBlock id are skipped. */
	fun count(inventory: Inventory): Map<String, InventoryDiff.Stack> {
		val counts = HashMap<String, InventoryDiff.Stack>()
		for (slot in 0 until minOf(inventory.containerSize, SLOT_CACHE)) {
			val stack = inventory.getItem(slot)
			if (stack.isEmpty) continue
			val id = id(slot, stack) ?: continue
			val previous = counts[id]
			counts[id] = if (previous == null) InventoryDiff.Stack(stack.count, stack.hoverName.string)
			else InventoryDiff.Stack(previous.count + stack.count, previous.name)
		}
		return counts
	}

	fun clearCache() {
		cachedData.fill(null)
		cachedIds.fill(null)
	}

	private fun id(slot: Int, stack: ItemStack): String? {
		val data = stack.get(DataComponents.CUSTOM_DATA) ?: return null
		if (cachedData[slot] !== data) {
			cachedData[slot] = data
			cachedIds[slot] = SkyBlockItemIds.priceId(data.copyTag()).takeIf(LootTotals.ITEM_KEY::matches)
		}
		return cachedIds[slot]
	}
}
