package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.foraging.TreeRecorder
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Zero-tick swap guard on the client's packet send path. */
@Mixin(ClientCommonPacketListenerImpl::class)
abstract class ClientCommonPacketListenerMixin {
	@Inject(method = ["send(Lnet/minecraft/network/protocol/Packet;)V"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenGuardHotbarSwap(packet: Packet<*>, ci: CallbackInfo) {
		if (packet is ServerboundSetCarriedItemPacket && HotbarSwapGuard.shouldCancel(packet)) {
			ci.cancel()
			return
		}
		TreeRecorder.onOutgoingPacket(packet)
	}
}
