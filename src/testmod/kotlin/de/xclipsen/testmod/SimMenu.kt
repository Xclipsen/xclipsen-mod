package de.xclipsen.testmod

import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleContainer
import net.minecraft.world.SimpleMenuProvider
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.DyeColor
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ItemLore

/** Server menus as SkyBlock has them: a chest of buttons between black glass, from which nothing can be taken. Server thread. */
internal object SimMenu {
	/** Opens it for [player] and tells every plain click on a slot of the chest to [onClick]. */
	fun open(player: ServerPlayer, title: String, rows: Int, items: Map<Int, ItemStack>, onClick: (ServerPlayer, Int) -> Unit) {
		val container = SimpleContainer(rows * 9)
		for (slot in 0 until rows * 9) container.setItem(slot, items[slot] ?: button(ItemStack(Items.STAINED_GLASS_PANE.pick(DyeColor.BLACK)), " "))
		val type = if (rows == 3) MenuType.GENERIC_9x3 else if (rows == 4) MenuType.GENERIC_9x4 else MenuType.GENERIC_9x6
		player.openMenu(SimpleMenuProvider({ id, inventory, _ -> Buttons(type, id, inventory, container, rows, onClick) }, Component.literal(title)))
	}

	/** [stack] with a [name] and [lore] of its own. */
	fun button(stack: ItemStack, name: String, lore: List<String> = emptyList()): ItemStack = stack.apply {
		set(DataComponents.CUSTOM_NAME, Component.literal(name))
		if (lore.isNotEmpty()) set(DataComponents.LORE, ItemLore(lore.map { Component.literal(it) }))
	}

	private class Buttons(type: MenuType<ChestMenu>, id: Int, inventory: Inventory, container: SimpleContainer, private val rows: Int, private val onClick: (ServerPlayer, Int) -> Unit) :
		ChestMenu(type, id, inventory, container, rows) {
		override fun clicked(slotId: Int, button: Int, input: ContainerInput, player: Player) {
			if (player is ServerPlayer && slotId in 0 until rows * 9 && input == ContainerInput.PICKUP) onClick(player, slotId)
			// The client has predicted that the item moves.
			sendAllDataToRemote()
		}

		override fun quickMoveStack(player: Player, index: Int): ItemStack = ItemStack.EMPTY

		override fun stillValid(player: Player): Boolean = true
	}
}
