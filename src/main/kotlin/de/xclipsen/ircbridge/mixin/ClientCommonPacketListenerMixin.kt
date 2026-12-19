package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.MineshaftAutoWarpFeature
import de.xclipsen.ircbridge.MiningDiagnostics
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Zero-tick swap guard on the client's packet send path, the mining diagnostic's view of outgoing block actions, and
 * the AutoWarp's view of every outgoing command.
 */
@Mixin(ClientCommonPacketListenerImpl::class)
abstract class ClientCommonPacketListenerMixin {
	@Inject(method = ["send(Lnet/minecraft/network/protocol/Packet;)V"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenGuardHotbarSwap(packet: Packet<*>, ci: CallbackInfo) {
		if (packet is ServerboundSetCarriedItemPacket && HotbarSwapGuard.shouldCancel(packet)) ci.cancel()
	}

	/** Mining diagnostic: start, abort and stop of a dig with their prediction sequence (read-only, never cancels). */
	@Inject(method = ["send(Lnet/minecraft/network/protocol/Packet;)V"], at = [At("HEAD")])
	private fun xclipsenObserveBlockAction(packet: Packet<*>, ci: CallbackInfo) {
		if (packet is ServerboundPlayerActionPacket && MiningDiagnostics.recording) MiningDiagnostics.onActionSent(packet)
	}

	/** Commands of other mods (e.g. a party transfer reply) count toward the AutoWarp's command gap (read-only). */
	@Inject(method = ["send(Lnet/minecraft/network/protocol/Packet;)V"], at = [At("HEAD")])
	private fun xclipsenObserveCommand(packet: Packet<*>, ci: CallbackInfo) {
		if (packet is ServerboundChatCommandPacket || packet is ServerboundChatCommandSignedPacket) {
			MineshaftAutoWarpFeature.onCommandSent(System.currentTimeMillis())
		}
	}
}
