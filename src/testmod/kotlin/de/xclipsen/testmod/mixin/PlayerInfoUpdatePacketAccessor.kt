package de.xclipsen.testmod.mixin

import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Mutable
import org.spongepowered.asm.mixin.gen.Accessor

/** The packet has no public constructor for entries of no real player; the fake tab-list lines set them here. */
@Mixin(ClientboundPlayerInfoUpdatePacket::class)
interface PlayerInfoUpdatePacketAccessor {
	@Mutable
	@Accessor("entries")
	fun xclipsenSimSetEntries(entries: List<ClientboundPlayerInfoUpdatePacket.Entry>)
}
