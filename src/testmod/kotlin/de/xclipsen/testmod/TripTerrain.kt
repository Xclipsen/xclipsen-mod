package de.xclipsen.testmod

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.StairBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import java.util.IdentityHashMap

/** The test world's blocks for [TripReference]; loads the chunks it looks at. Server thread only. */
class TripTerrain(private val level: ServerLevel) : TripReference.Terrain {
	private val chunks = Long2ObjectOpenHashMap<LevelChunk>()
	private val cells = IdentityHashMap<BlockState, TripReference.Cell>()
	private val pos = BlockPos.MutableBlockPos()
	private var lastKey = Long.MIN_VALUE
	private var last: LevelChunk? = null

	override fun at(x: Int, y: Int, z: Int): TripReference.Cell {
		if (y < level.minY || y > level.maxY) return NOTHING
		val key = ChunkPos.pack(x shr 4, z shr 4)
		val chunk = if (key == lastKey) last!! else chunks.computeIfAbsent(key) { level.getChunk(x shr 4, z shr 4) }
		lastKey = key
		last = chunk
		pos.set(x, y, z)
		val state = chunk.getBlockState(pos)
		return cells.getOrPut(state) { cell(state) }
	}

	private fun cell(state: BlockState): TripReference.Cell {
		if (state.isAir) return NOTHING
		val shape = state.getCollisionShape(level, pos)
		val harmful = state.fluidState.`is`(FluidTags.LAVA) || HARMFUL.any { state.`is`(it) }
		val drag = when {
			state.fluidState.`is`(FluidTags.WATER) -> WATER_DRAG
			state.`is`(Blocks.SOUL_SAND) || state.`is`(Blocks.HONEY_BLOCK) -> STICKY_DRAG
			else -> 1.0
		}
		if (shape.isEmpty) return TripReference.Cell(0.0, 0.0, harmful = harmful, drag = drag)
		return TripReference.Cell(shape.min(Direction.Axis.Y), shape.max(Direction.Axis.Y), state.block is StairBlock, harmful, drag)
	}

	private companion object {
		val NOTHING = TripReference.Cell(0.0, 0.0)
		const val WATER_DRAG = 5.0
		const val STICKY_DRAG = 2.5
		val HARMFUL = listOf(
			Blocks.FIRE, Blocks.SOUL_FIRE, Blocks.MAGMA_BLOCK, Blocks.CACTUS, Blocks.SWEET_BERRY_BUSH, Blocks.WITHER_ROSE, Blocks.CAMPFIRE,
			Blocks.SOUL_CAMPFIRE, Blocks.POWDER_SNOW, Blocks.COBWEB,
		)
	}
}
