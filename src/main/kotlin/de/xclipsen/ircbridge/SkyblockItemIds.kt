package de.xclipsen.ircbridge

import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData

/** SkyBlock item ids (the `id` of an item's custom data, e.g. `ASPECT_OF_THE_VOID`) and display ids for item checks. */
object SkyblockItemIds {
	/** The SkyBlock id of [stack], or "" for vanilla items and empty stacks. */
	fun of(stack: ItemStack): String = if (stack.isEmpty) "" else of(stack.get(DataComponents.CUSTOM_DATA))

	/** The SkyBlock id in [data], or "". */
	fun of(data: CustomData?): String = data?.copyTag()?.getString("id")?.orElse("")?.trim().orEmpty()

	/** The SkyBlock id of [stack], else its registry id (`minecraft:iron_sword`); "" for an empty stack. */
	fun orRegistryId(stack: ItemStack): String {
		if (stack.isEmpty) return ""
		return of(stack).ifEmpty { BuiltInRegistries.ITEM.getKey(stack.item).toString() }
	}
}
