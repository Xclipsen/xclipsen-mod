package de.xclipsen.ircbridge.automation.travel

import de.xclipsen.ircbridge.automation.EtherwarpRays
import de.xclipsen.ircbridge.automation.LoadedChunks
import de.xclipsen.ircbridge.automation.WarpCells
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos

/**
 * Where the feet go for a block somebody named: [y], null when nobody can stand there or, until its chunk [isLoaded], when the
 * island as it is remembered does not say.
 */
internal class FeetBlock(val y: Int?, val isLoaded: Boolean) {
	companion object {
		fun of(level: ClientLevel, block: BlockPos): FeetBlock {
			if (LoadedChunks.get(level, block.x shr 4, block.z shr 4) != null) return FeetBlock(feetY(EtherwarpRays.levelCells(level), block.x, block.y, block.z), true)
			val stands = StandCache.island.known(ChunkPos.pack(block.x shr 4, block.z shr 4))?.stands
			return FeetBlock(stands?.let { feetY(it, block.x, block.y, block.z) }, false)
		}
	}
}

/** A coordinate read off the F3 screen may be the floor block, or the air over a slab. */
private val FEET_OFFSETS = intArrayOf(0, 1, -1, 2, -2)

/**
 * The feet cell meant by the block (x, y, z): itself, the one on top of it or the next one below, on dry ground or on the ground
 * under water ([LiquidCells.ground]); null when nobody can stand there.
 */
internal fun feetY(cells: WarpCells, x: Int, y: Int, z: Int): Int? =
	FEET_OFFSETS.map { y + it }.firstOrNull { WalkCells.standable(cells, x, it, z) || LiquidCells.surface(cells, BlockPos.asLong(x, it, z)) != null }

/** The same by the floors of a chunk that is only remembered. */
internal fun feetY(stands: ChunkStands, x: Int, y: Int, z: Int): Int? =
	FEET_OFFSETS.map { y + it }.firstOrNull { stands.find((z and 15 shl 4) or (x and 15), it) >= 0 }
