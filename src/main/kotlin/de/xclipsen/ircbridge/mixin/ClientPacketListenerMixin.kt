package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.SvenSolverFeature
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/**
 * Packets once the client thread handles them. Each handler first runs on the network thread, which only queues the
 * packet for the client thread and leaves by an exception in `ensureRunningOnSameThread`; RETURN, or a point after
 * that check, is only reached on the client thread.
 */
@Mixin(ClientPacketListener::class)
abstract class ClientPacketListenerMixin {
	/** Server position packets, after the player was moved. */
	@Inject(method = ["handleMovePlayer(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V"], at = [At("RETURN")])
	private fun xclipsenPositionApplied(packet: ClientboundPlayerPositionPacket, ci: CallbackInfo) {
		HideonleafBot.onServerPositionApplied()
	}

	/** Particle packets with their count and centre (the spawned particles are spread around it), read-only. */
	@Inject(
		method = ["handleParticleEvent(Lnet/minecraft/network/protocol/game/ClientboundLevelParticlesPacket;)V"],
		at = [At(
			value = "INVOKE",
			target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
			shift = At.Shift.AFTER,
		)],
	)
	private fun xclipsenParticlesReceived(packet: ClientboundLevelParticlesPacket, ci: CallbackInfo) {
		if (SvenSolverFeature.collectingSouls) SvenSolverFeature.onLevelParticles(packet)
	}
}
