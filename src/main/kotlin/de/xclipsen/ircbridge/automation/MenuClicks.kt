package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.GuiRecorder
import net.minecraft.client.Minecraft
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput

/**
 * A mod feature's click on a server menu slot: a plain left click (PICKUP, button 0), as a player clicks an item, sent
 * only while [menu] is the open one and the slot exists; the GUI recorder marks it as automated. Shared by the
 * Experimentation Table solver, the Maddox menus of Mob Killing's slayer and [MenuWalk]; the callers keep their own
 * pacing (the table's minimum gap and lag check, the human gaps of the other two).
 */
internal object MenuClicks {
	fun leftClick(client: Minecraft, menu: AbstractContainerMenu, slotId: Int): Boolean {
		val player = client.player ?: return false
		val gameMode = client.gameMode ?: return false
		if (player.containerMenu !== menu || slotId !in menu.slots.indices) return false
		GuiRecorder.noteAutomatedClick()
		gameMode.handleContainerInput(menu.containerId, slotId, 0, ContainerInput.PICKUP, player)
		return true
	}
}
