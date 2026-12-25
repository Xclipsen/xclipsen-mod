package de.xclipsen.testmod.mixin

import de.xclipsen.testmod.TravelSimulation
import io.netty.channel.ChannelFutureListener
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.server.network.ServerCommonPacketListenerImpl
import net.minecraft.server.network.ServerGamePacketListenerImpl
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** A teleport reaches the client [de.xclipsen.testmod.SimSettings.POSITION_DELAY] ticks after the server made it. */
@Mixin(ServerCommonPacketListenerImpl::class)
abstract class ServerCommonPacketListenerImplMixin {
	@Inject(
		method = ["send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun xclipsenDelayPosition(packet: Packet<*>, listener: ChannelFutureListener?, info: CallbackInfo) {
		val connection = this as Any as? ServerGamePacketListenerImpl ?: return
		if (packet is ClientboundPlayerPositionPacket && TravelSimulation.holds(connection, packet)) info.cancel()
	}
}
