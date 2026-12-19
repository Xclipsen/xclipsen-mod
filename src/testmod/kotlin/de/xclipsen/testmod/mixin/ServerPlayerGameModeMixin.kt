package de.xclipsen.testmod.mixin

import de.xclipsen.testmod.MiningSimulation
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.level.ServerPlayerGameMode
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.gen.Accessor
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

/** The player a game mode belongs to (the field is protected). */
@Mixin(ServerPlayerGameMode::class)
interface ServerPlayerGameModeAccessor {
	@Accessor("player")
	fun xclipsenSimPlayer(): ServerPlayer
}

/**
 * Hypixel-style mining in the Dwarven Mines test world: the player's dig actions go to [MiningSimulation] instead of
 * vanilla block breaking (server thread; `handlePlayerAction` acknowledges the sequence afterwards as usual).
 */
@Mixin(ServerPlayerGameMode::class)
abstract class ServerPlayerGameModeMixin {
	@Inject(method = ["handleBlockBreakAction"], at = [At("HEAD")], cancellable = true)
	private fun xclipsenSimDig(pos: BlockPos, action: ServerboundPlayerActionPacket.Action, direction: Direction, maxY: Int, sequence: Int, ci: CallbackInfo) {
		val player = (this as Any as ServerPlayerGameModeAccessor).xclipsenSimPlayer()
		if (MiningSimulation.onBlockBreakAction(player, pos, action)) ci.cancel()
	}
}
