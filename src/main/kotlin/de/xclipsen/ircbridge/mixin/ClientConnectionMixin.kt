package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.EtherwarpWaypointAssist
import de.xclipsen.ircbridge.MousematFeature
import de.xclipsen.ircbridge.PartyFinderFeature
import de.xclipsen.ircbridge.ProfilesFeature
import de.xclipsen.ircbridge.ClientSessionLifecycle
import de.xclipsen.ircbridge.ServerTickTracker
import de.xclipsen.ircbridge.automation.HumanRotation
import de.xclipsen.ircbridge.hideonleaf.HideonleafTelemetry
import de.xclipsen.ircbridge.automation.travel.EtherwarpStep
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import net.minecraft.network.Connection
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.client.Minecraft
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(Connection::class)
abstract class ClientConnectionMixin {
	@Inject(
		method = ["channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V"],
		at = [At("HEAD")],
		cancellable = true,
	)
	private fun onChannelRead(context: ChannelHandlerContext, packet: Packet<*>, ci: CallbackInfo) {
		// Profiles' Prevent Reopen drops a reopened swap menu here, where Shizo's packet event fires, after closing it server-side.
		if (packet is ClientboundOpenScreenPacket && ProfilesFeature.shouldSuppressOpenScreen(packet)) {
			ci.cancel()
			return
		}
		if (packet is ClientboundPingPacket) {
			ServerTickTracker.onServerTick()
		}
		if (packet is ClientboundPlayerPositionPacket) {
			MousematFeature.onServerTeleport()
			EtherwarpWaypointAssist.onServerTeleport()
			EtherwarpStep.onServerTeleport()
			HideonleafTelemetry.onPositionPacket(packet)
		}
		when (packet) {
			is ClientboundOpenScreenPacket -> dispatchPartyFinderPacket {
				PartyFinderFeature.onServerContainerOpen(packet.containerId, packet.title)
			}
			is ClientboundContainerClosePacket -> dispatchPartyFinderPacket {
				PartyFinderFeature.onServerContainerClose(packet.containerId)
			}
			is ClientboundContainerSetContentPacket -> {
				val items = packet.items().map { it.copy() }
				dispatchPartyFinderPacket {
					PartyFinderFeature.onServerContainerContent(packet.containerId(), packet.stateId(), items)
				}
			}
			is ClientboundContainerSetSlotPacket -> {
				val item = packet.item.copy()
				dispatchPartyFinderPacket {
					PartyFinderFeature.onServerContainerSlot(packet.containerId, packet.stateId, packet.slot, item)
				}
			}
		}
	}

	// The rotation the server has last got, for teleport clicks that wait until it matches the camera.
	@Inject(
		method = ["send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V"],
		at = [At("HEAD")],
	)
	private fun onSend(packet: Packet<*>, listener: ChannelFutureListener?, flush: Boolean, ci: CallbackInfo) {
		when (packet) {
			is ServerboundMovePlayerPacket -> if (packet.hasRotation()) HumanRotation.onRotationSent(packet.getYRot(0.0f), packet.getXRot(0.0f))
			is ServerboundAcceptTeleportationPacket -> HumanRotation.onRotationSent(packet.yRot(), packet.xRot())
		}
	}

	private fun dispatchPartyFinderPacket(action: () -> Unit) {
		val generation = ClientSessionLifecycle.snapshot()
		Minecraft.getInstance().execute {
			if (ClientSessionLifecycle.isCurrent(generation)) action()
		}
	}
}
