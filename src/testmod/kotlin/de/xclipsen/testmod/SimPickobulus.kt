package de.xclipsen.testmod

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.LevelEvent
import net.minecraft.world.level.block.state.BlockState

/**
 * Server side of a simulated Pickobulus for the commission walker's sim runs ([WalkerSim]): the blocks the client's
 * prediction names (the Pickobulus Helper's fixed rule) that the sim can mine break at once, leave what a dug one leaves
 * ([MiningOreRules.leftover]), regenerate like it ([MiningSimulation.regenDelay]) and count for the fake commissions. The
 * cooldown and the throw belong to the caller: the walker harness, or [SimPickaxeAbility] for the mod's own right click,
 * whose blocks break like the player's own ([MiningSimulation.breakByPickobulus]: statistics, Titanium, Tasty Mithril).
 * Server thread only; every ore comes back before the world saves.
 */
object SimPickobulus {
	private val LOGGER = TestWorld.LOGGER
	private const val SET_FLAGS = Block.UPDATE_CLIENTS or Block.UPDATE_KNOWN_SHAPE

	private val regen = MiningRegen<BlockState>()

	/**
	 * Breaks the mineable ores among [positions], as [player]'s own throw when given; returns their families (logged as one
	 * PICKOBULUS line).
	 */
	fun blast(server: MinecraftServer, impact: BlockPos, positions: List<BlockPos>, player: ServerPlayer? = null): Map<String, Int> {
		if (!MiningSimulation.active) return emptyMap()
		val level = server.overworld()
		val now = server.tickCount
		val broken = HashMap<String, Int>()
		for (pos in positions) {
			if (player != null) {
				MiningSimulation.breakByPickobulus(server, player, pos)?.let { broken.merge(it, 1, Int::plus) }
				continue
			}
			val state = level.getBlockState(pos)
			val family = MiningOreRules.mineableFamily(state.block, pos.z) ?: continue
			level.levelEvent(null, LevelEvent.PARTICLES_DESTROY_BLOCK, pos, Block.getId(state))
			level.setBlock(pos, MiningOreRules.leftover(family).defaultBlockState(), SET_FLAGS)
			regen.schedule(pos.asLong(), now + MiningSimulation.regenDelay(family), state)
			broken.merge(family, 1, Int::plus)
			// Blocks a Pickobulus breaks count for the commissions like dug ones.
			SimCommissions.onBreak(server, family, pos)
		}
		LOGGER.info(
			"[MiningSim] PICKOBULUS at {} broke {} of {} predicted: {}",
			impact.toShortString(), broken.values.sum(), positions.size, broken.entries.joinToString(",") { "${it.key}=${it.value}" },
		)
		return broken
	}

	fun tick(server: MinecraftServer) {
		if (!MiningSimulation.active || regen.size == 0) return
		val level = server.overworld()
		val now = server.tickCount
		for ((key, state) in regen.due(now)) {
			if (MiningSimulation.isOccupied(level, BlockPos.of(key))) regen.schedule(key, now + MiningSimulation.OCCUPIED_RETRY_TICKS, state)
			else restore(level, key, state)
		}
	}

	/** Before the world saves (and on stop): every blasted ore comes back. */
	fun restoreAll(server: MinecraftServer) {
		if (regen.size == 0) return
		val level = server.overworld()
		var restored = 0
		for ((key, state) in regen.drainAll()) if (restore(level, key, state)) restored++
		LOGGER.info("[MiningSim] Restored {} Pickobulus ores before the world saves", restored)
	}

	private fun restore(level: ServerLevel, key: Long, state: BlockState): Boolean {
		val pos = BlockPos.of(key)
		if (!MiningOreRules.isMinedOut(level.getBlockState(pos).block, state.block, pos.z)) return false
		level.setBlock(pos, state, SET_FLAGS)
		if (SimSettings.MINING_TRACE.value) LOGGER.info("[MiningSim] PICKOBULUS REGEN {} at {}", BuiltInRegistries.BLOCK.getKey(state.block).path, pos.toShortString())
		return true
	}
}
