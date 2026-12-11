package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.automation.travel.TeleportWatch
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Server position packets once the client applied them. The handler first runs on the network thread, which only
 * queues the packet for the client thread (and leaves by an exception); RETURN is reached on the client thread, after
 * the player was moved.
 */
@Mixin(ClientPacketListener::class)
abstract class ClientPacketListenerMixin {
	@Inject(method = ["handleMovePlayer(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V"], at = [At("RETURN")])
	private fun xclipsenPositionApplied(packet: ClientboundPlayerPositionPacket, ci: CallbackInfo) {
		TeleportWatch.onServerPositionApplied()
	}
}
