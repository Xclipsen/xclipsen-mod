package de.xclipsen.ircbridge.mixin

import de.xclipsen.ircbridge.SvenSolverFeature
import de.xclipsen.ircbridge.automation.safety.ServerHeldSlots
import de.xclipsen.ircbridge.automation.safety.ServerRotations
import de.xclipsen.ircbridge.hideonleaf.HideonleafBot
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundPlayerRotationPacket
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket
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
	/** Server position packets on the client thread, before the player is moved: the rotation they start from (read-only). */
	@Inject(
		method = ["handleMovePlayer(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V"],
		at = [At(
			value = "INVOKE",
			target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
			shift = At.Shift.AFTER,
		)],
	)
	private fun xclipsenPositionReceived(packet: ClientboundPlayerPositionPacket, ci: CallbackInfo) {
		ServerRotations.beforePacket()
	}

	/** Server position packets, after the player was moved. */
	@Inject(method = ["handleMovePlayer(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V"], at = [At("RETURN")])
	private fun xclipsenPositionApplied(packet: ClientboundPlayerPositionPacket, ci: CallbackInfo) {
		HideonleafBot.onServerPositionApplied()
		ServerRotations.afterPacket("position packet")
	}

	/** Server rotation packets on the client thread, before the player is turned (read-only). */
	@Inject(
		method = ["handleRotatePlayer(Lnet/minecraft/network/protocol/game/ClientboundPlayerRotationPacket;)V"],
		at = [At(
			value = "INVOKE",
			target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
			shift = At.Shift.AFTER,
		)],
	)
	private fun xclipsenRotationReceived(packet: ClientboundPlayerRotationPacket, ci: CallbackInfo) {
		ServerRotations.beforePacket()
	}

	/** Server rotation packets, after the player was turned: the turn they forced ([ServerRotations]). */
	@Inject(method = ["handleRotatePlayer(Lnet/minecraft/network/protocol/game/ClientboundPlayerRotationPacket;)V"], at = [At("RETURN")])
	private fun xclipsenRotationApplied(packet: ClientboundPlayerRotationPacket, ci: CallbackInfo) {
		ServerRotations.afterPacket("rotation packet")
	}

	/** Server held-slot packets, after the slot was set: a slot change the server forced ([ServerHeldSlots]). */
	@Inject(method = ["handleSetHeldSlot(Lnet/minecraft/network/protocol/game/ClientboundSetHeldSlotPacket;)V"], at = [At("RETURN")])
	private fun xclipsenHeldSlotApplied(packet: ClientboundSetHeldSlotPacket, ci: CallbackInfo) {
		ServerHeldSlots.onPacket()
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
