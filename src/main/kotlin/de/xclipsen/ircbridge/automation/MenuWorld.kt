package de.xclipsen.ircbridge.automation

import de.xclipsen.ircbridge.automation.safety.BotScreenPolicy
import de.xclipsen.ircbridge.hasRawItem
import de.xclipsen.ircbridge.raw
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.Slot

/** An item in one of a chest's own slots: its menu index, its name and its lore, without formatting. */
internal data class MenuItem(val index: Int, val name: String, val lore: List<String>)

/** An open chest menu; [items] are those of its own slots, never the player's inventory below them. */
internal data class OpenMenu(val id: Int, val title: String, val items: List<MenuItem>)

/**
 * Counts the menus and inventories the client itself closed: Escape or the inventory key, by the player, or a mod
 * (`LocalPlayer.closeContainer`, which tells the server). A close the server sends takes another way
 * (`clientSideCloseContainer`) and does not count, nor does a menu it opens over the last one. Client thread.
 */
internal object MenuCloses {
	var count = 0L
		private set

	fun onClose() {
		count++
	}
}

/** What a [MenuWalk] sees of the game and does there, so its rules can be tested without it. */
internal interface MenuWorld {
	/** Any screen: a menu, chat, the pause menu. */
	val screenOpen: Boolean

	/** How many menus and inventories the client itself has closed so far ([MenuCloses]), not the server. */
	val closes: Long

	/** The open menu of the server, or null. */
	fun menu(): OpenMenu?

	/** Whether [command] may go out without following the last command too closely. */
	fun maySend(command: String, now: Long): Boolean

	/** Sends the chat command [command] (without the slash), as if the player typed it. */
	fun send(command: String, now: Long)

	/** A left click on slot [index] of the open menu [menuId]; false when that is not possible. */
	fun click(menuId: Int, index: Int): Boolean

	/** Closes the open menu, as Escape does. */
	fun close()
}

/** The running client. Client thread. */
internal object ClientMenuWorld : MenuWorld {
	/** Least time between two of the same command, however often a walk is begun and cancelled. */
	private const val SAME_COMMAND_GAP_MS = 3_000L

	private var lastCommand = ""
	private var lastCommandMs = 0L

	private val client: Minecraft get() = Minecraft.getInstance()

	private val menuScreen: AbstractContainerScreen<*>?
		get() = client.gui.screen()?.takeIf(BotScreenPolicy::isServerMenu) as? AbstractContainerScreen<*>

	override val screenOpen: Boolean get() = client.gui.screen() != null

	override val closes: Long get() = MenuCloses.count

	override fun menu(): OpenMenu? = menuScreen?.let { OpenMenu(it.menu.containerId, title(it), itemsOf(it.menu.slots)) }

	override fun maySend(command: String, now: Long): Boolean =
		SentCommands.maySend(now) && (command != lastCommand || now - lastCommandMs >= SAME_COMMAND_GAP_MS)

	override fun send(command: String, now: Long) {
		val connection = client.player?.connection ?: return
		connection.sendCommand(command)
		SentCommands.onSent(now)
		lastCommand = command
		lastCommandMs = now
	}

	override fun click(menuId: Int, index: Int): Boolean {
		val menu = menuScreen?.menu ?: return false
		if (menu.containerId != menuId || menu.slots.getOrNull(index)?.let(::isOwnSlot) != true) return false
		return MenuClicks.leftClick(client, menu, index)
	}

	override fun close() {
		client.player?.closeContainer()
	}

	fun title(screen: Screen): String = plain(screen.title.string)

	/** The items in the chest's own slots of a menu's [slots], as the server sent them. */
	fun itemsOf(slots: List<Slot>): List<MenuItem> = slots.filter { isOwnSlot(it) && it.hasRawItem() }.map { slot ->
		val stack = slot.raw
		MenuItem(slot.index, plain(stack.hoverName.string), stack.get(DataComponents.LORE)?.lines().orEmpty().map { plain(it.string) })
	}

	private fun isOwnSlot(slot: Slot): Boolean = slot.container !is Inventory

	private fun plain(text: String): String = ChatFormatting.stripFormatting(text).orEmpty().trim()
}
