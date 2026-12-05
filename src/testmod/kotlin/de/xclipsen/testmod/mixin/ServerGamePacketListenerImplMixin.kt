package de.xclipsen.testmod.mixin

import de.xclipsen.testmod.TestWorld
import net.minecraft.server.network.ServerGamePacketListenerImpl
import org.objectweb.asm.Opcodes
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Redirect

/**
 * Vanilla 26.3 disconnects a player whose client sends a second position packet within one server tick
 * ("Invalid move player packet received"). Zero-ping etherwarp mods do exactly that and Hypixel accepts it, so the
 * Galatea test world does too; every other world keeps the vanilla check.
 */
@Mixin(ServerGamePacketListenerImpl::class)
abstract class ServerGamePacketListenerImplMixin {
	@Redirect(
		method = ["handleMovePlayer"],
		at = [
			At(
				value = "FIELD",
				target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;receivedPositionThisTick:Z",
				opcode = Opcodes.GETFIELD,
			),
		],
	)
	private fun xclipsenAllowSecondPositionPacket(listener: ServerGamePacketListenerImpl): Boolean =
		!TestWorld.active && (listener as ServerGamePacketListenerImplAccessor).xclipsenReceivedPositionThisTick()
}

@Mixin(ServerGamePacketListenerImpl::class)
interface ServerGamePacketListenerImplAccessor {
	@Accessor("receivedPositionThisTick")
	fun xclipsenReceivedPositionThisTick(): Boolean
}
