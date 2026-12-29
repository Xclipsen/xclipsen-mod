package de.xclipsen.testmod

import com.mojang.authlib.GameProfile
import de.xclipsen.testmod.mixin.PlayerInfoUpdatePacketAccessor
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.GameType
import java.util.EnumSet
import java.util.Locale
import java.util.UUID

/**
 * Lines of the tab list as Hypixel writes its widgets: one listed entry per line, sorted by its profile name. [widget] keeps the
 * lines of one owner together and apart from the others'. Server thread.
 */
internal class SimTabLines(private val widget: String) {
	private var shown = 0

	fun show(server: MinecraftServer, lines: List<Component>) {
		val entries = lines.mapIndexed { index, text ->
			val id = entryId(index)
			ClientboundPlayerInfoUpdatePacket.Entry(id, GameProfile(id, entryName(index)), true, 0, GameType.SURVIVAL, text, false, 0, null)
		}
		val packet = ClientboundPlayerInfoUpdatePacket(
			EnumSet.of(
				ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER,
				ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED,
				ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME,
			),
			emptyList(),
		)
		(packet as Any as PlayerInfoUpdatePacketAccessor).xclipsenSimSetEntries(entries)
		server.playerList.broadcastAll(packet)
		shown = maxOf(shown, lines.size)
	}

	fun remove(server: MinecraftServer) {
		if (shown == 0) return
		server.playerList.broadcastAll(ClientboundPlayerInfoRemovePacket((0 until shown).map(::entryId)))
		shown = 0
	}

	/** Another server: nothing of this is shown there. */
	fun reset() {
		shown = 0
	}

	private fun entryName(index: Int) = String.format(Locale.ROOT, "!xsim-%s-%02d", widget, index)

	private fun entryId(index: Int): UUID = UUID.nameUUIDFromBytes("xclipsen-testmod-$widget-$index".toByteArray())
}
