package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft

/** The tab list as plain lines in display order, for reading Hypixel's tab widgets ("Commissions:", "Frozen Corpses:"). */
internal object TabListLines {
	/** Hypixel orders its entries by profile name; formatting and control characters are removed. */
	fun read(client: Minecraft): List<String> = client.connection?.listedOnlinePlayers.orEmpty()
		.sortedBy { it.profile.name() }
		.mapNotNull { entry -> entry.tabListDisplayName?.string?.let { ChatFormatting.stripFormatting(it).orEmpty().filterNot(Char::isISOControl) } }
}
