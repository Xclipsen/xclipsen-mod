package de.xclipsen.ircbridge

import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/**
 * The item the server put into a menu slot. Reads the container's backing list, so display-only
 * getItem() replacements by other mods (for example SkyHanni's ReplaceItemEvent) are ignored.
 */
internal val Slot.raw: ItemStack
	get() = (container as? SimpleContainer)?.items?.getOrNull(containerSlot) ?: item

internal fun Slot.hasRawItem(): Boolean = !raw.isEmpty
