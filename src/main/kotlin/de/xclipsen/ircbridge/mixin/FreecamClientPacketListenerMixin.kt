package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.freecam.FreecamBoxPicker
import net.minecraft.client.multiplayer.ClientPacketListener
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Freecam box picker: a server teleport closes the picker. RETURN is reached only on the client thread; the first call on
 * the network thread leaves by an exception after scheduling the packet there.
 */
@Mixin(ClientPacketListener::class)
abstract class FreecamClientPacketListenerMixin {
	@Inject(method = ["handleMovePlayer(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V"], at = [At("RETURN")])
	private fun xclipsenFreecamServerTeleport(ci: CallbackInfo) {
		FreecamBoxPicker.onServerTeleport()
	}
}
