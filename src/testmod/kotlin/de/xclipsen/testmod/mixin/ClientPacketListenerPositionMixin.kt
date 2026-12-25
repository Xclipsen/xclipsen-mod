package de.xclipsen.testmod.mixin

import de.xclipsen.testmod.TravelTrips
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** Tells the travel trips when the server's position (a warp's landing, a lag back) has moved the player. */
@Mixin(ClientPacketListener::class)
abstract class ClientPacketListenerPositionMixin {
	@Inject(method = ["handleMovePlayer"], at = [At("TAIL")])
	private fun xclipsenNotePosition(packet: ClientboundPlayerPositionPacket, info: CallbackInfo) {
		TravelTrips.onServerPosition()
	}
}
