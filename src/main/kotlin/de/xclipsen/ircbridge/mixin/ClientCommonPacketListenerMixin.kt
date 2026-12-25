package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.HotbarSwapGuard
import de.xclipsen.ircbridge.automation.SentCommands
import de.xclipsen.ircbridge.MiningDiagnostics
import de.xclipsen.ircbridge.automation.travel.WarpWatch
import de.xclipsen.ircbridge.debug.PathMeasure
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Zero-tick swap guard on the client's packet send path, the mining diagnostic's view of outgoing block actions, the
 * path recording's view of use clicks, and the AutoWarp's view of every outgoing command.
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

	/** Path recording: a use click, with or without a block under the crosshair (read-only, never cancels). */
	@Inject(method = ["send(Lnet/minecraft/network/protocol/Packet;)V"], at = [At("HEAD")])
	private fun xclipsenObserveUse(packet: Packet<*>, ci: CallbackInfo) {
		if (PathMeasure.isRecording && (packet is ServerboundUseItemPacket || packet is ServerboundUseItemOnPacket)) PathMeasure.onUseSent()
	}

	/** Every command leaving the client (other mods' too) counts toward the automated commands' gap; warps are watched (read-only). */
	@Inject(method = ["send(Lnet/minecraft/network/protocol/Packet;)V"], at = [At("HEAD")])
	private fun xclipsenObserveCommand(packet: Packet<*>, ci: CallbackInfo) {
		val command = when (packet) {
			is ServerboundChatCommandPacket -> packet.command()
			is ServerboundChatCommandSignedPacket -> packet.command()
			else -> return
		}
		val now = System.currentTimeMillis()
		SentCommands.onSent(now)
		if (Minecraft.getInstance().isSameThread) WarpWatch.onCommand(command, now)
	}
}
