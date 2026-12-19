package de.xclipsen.ircbridge

import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack

/** SkyBlock item IDs, read from an item's custom data ("id", e.g. "ROYAL_PIGEON"). */
object SkyBlockItemIds {
	const val ROYAL_PIGEON = "ROYAL_PIGEON"

	/** The SkyBlock ID of [stack], or "" for an empty stack or an item without one. Copies the custom data: not per frame. */
	fun of(stack: ItemStack): String =
		if (stack.isEmpty) "" else stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getString("id")?.orElse("")?.trim().orEmpty()
}
