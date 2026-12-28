package de.xclipsen.ircbridge

import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent

/** The hover texts of a chat message (an Autopet rule, the item list of a "[Sacks]" summary). */
internal object ChatHover {
	fun texts(message: Component): List<String> = ArrayList<String>(2).also { collect(message, it) }

	private fun collect(text: Component, result: MutableList<String>) {
		(text.style.hoverEvent as? HoverEvent.ShowText)?.let { result += it.value().string }
		text.siblings.forEach { collect(it, result) }
	}
}
