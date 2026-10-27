package de.xclipsen.ircbridge

import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.MutableComponent

/**
 * One prefix style for every message the mod shows the local player: a dark-aqua `▌` bar and the feature name in aqua
 * (matching [DevStatusFormatter]), followed by the message coloured by its level. Sending is client-side only and hops
 * to the client thread when called from elsewhere, so background callbacks can use it directly.
 */
object XclipsenChat {
	enum class Level(val color: ChatFormatting) {
		INFO(ChatFormatting.GRAY),
		SUCCESS(ChatFormatting.GREEN),
		WARN(ChatFormatting.YELLOW),
		ERROR(ChatFormatting.RED),
	}

	private const val DEFAULT_LABEL = "Xclipsen"

	fun info(feature: String?, message: String) = send(line(Level.INFO, feature, message))
	fun info(feature: String?, message: Component) = send(line(Level.INFO, feature, message))
	fun success(feature: String?, message: String) = send(line(Level.SUCCESS, feature, message))
	fun success(feature: String?, message: Component) = send(line(Level.SUCCESS, feature, message))
	fun warn(feature: String?, message: String) = send(line(Level.WARN, feature, message))
	fun warn(feature: String?, message: Component) = send(line(Level.WARN, feature, message))
	fun error(feature: String?, message: String) = send(line(Level.ERROR, feature, message))
	fun error(feature: String?, message: Component) = send(line(Level.ERROR, feature, message))

	fun infoLine(message: String): MutableComponent = line(Level.INFO, null, message)
	fun infoLine(feature: String?, message: String): MutableComponent = line(Level.INFO, feature, message)
	fun successLine(message: String): MutableComponent = line(Level.SUCCESS, null, message)
	fun successLine(feature: String?, message: String): MutableComponent = line(Level.SUCCESS, feature, message)
	fun warnLine(message: String): MutableComponent = line(Level.WARN, null, message)
	fun warnLine(feature: String?, message: String): MutableComponent = line(Level.WARN, feature, message)
	fun errorLine(message: String): MutableComponent = line(Level.ERROR, null, message)
	fun errorLine(feature: String?, message: String): MutableComponent = line(Level.ERROR, feature, message)

	fun line(level: Level, feature: String?, message: String): MutableComponent =
		line(level, feature, Component.literal(message))

	/** Builds a prefixed line; parts of [message] that carry their own colour keep it, the rest uses the level colour. */
	fun line(level: Level, feature: String?, message: Component): MutableComponent =
		prefix(feature).append(Component.empty().withStyle(level.color).append(message))

	/** The bare `▌ Feature ` prefix, for callers that assemble the rest of the line themselves. */
	fun prefix(feature: String?): MutableComponent =
		Component.literal("▌ ").withStyle(ChatFormatting.DARK_AQUA)
			.append(Component.literal(feature?.takeIf(String::isNotBlank) ?: DEFAULT_LABEL).withStyle(ChatFormatting.AQUA))
			.append(Component.literal(" "))

	/** Shows an already built component in the local chat, from any thread. */
	fun send(message: Component) {
		val client = Minecraft.getInstance() ?: return
		if (client.isSameThread) deliver(client, message) else client.execute { deliver(client, message) }
	}

	private fun deliver(client: Minecraft, message: Component) {
		val player = client.player
		if (player != null) {
			player.sendSystemMessage(message)
		} else {
			client.gui?.chat?.addClientSystemMessage(message)
		}
	}
}
