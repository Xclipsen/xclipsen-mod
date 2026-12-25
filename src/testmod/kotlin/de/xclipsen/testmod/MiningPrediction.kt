package de.xclipsen.testmod

import de.xclipsen.ircbridge.HypixelOres
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level

/**
 * Hand-off of the fake server's mining rules to the client (the integrated server and the client share the JVM): what
 * the client needs for the pingless prediction. Written by the server thread, read by the client thread.
 */
object MiningBridge {
	@Volatile
	var active = false

	@Volatile
	var miningSpeed = 0

	@Volatile
	var pingless = false
}

/**
 * Client half of pingless mining ([SimSettings.PINGLESS]): a block that breaks in one tick disappears on the client the
 * moment the attack starts, before the server answers; the server breaks it as soon as the start arrives and then
 * sends what the block leaves behind. Fabric's `AttackBlockCallback` runs at the start of `MultiPlayerGameMode.startDestroyBlock`; the
 * vanilla start (with the START packet) still follows.
 */
object MiningPrediction {
	fun onAttackBlock(player: Player, level: Level, pos: BlockPos): InteractionResult {
		if (!level.isClientSide() || !MiningBridge.active || !MiningBridge.pingless) return InteractionResult.PASS
		if (player.isSpectator || player.abilities.instabuild) return InteractionResult.PASS
		val state = level.getBlockState(pos)
		val ticks = MiningOreRules.miningTicks(state.block, pos.z, HypixelOres.toolBreakingPower(player.mainHandItem), MiningBridge.miningSpeed)
		if (ticks == 1) level.destroyBlock(pos, false)
		return InteractionResult.PASS
	}
}
