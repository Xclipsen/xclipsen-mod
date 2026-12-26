package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.ChunkStands
import de.xclipsen.ircbridge.automation.travel.IslandMap
import de.xclipsen.ircbridge.automation.travel.StandMap
import de.xclipsen.ircbridge.automation.travel.WalkPhysics

/** What the mod remembers of a stored island once it has seen all of it. */
internal object CrossIsland {
	private val known = HashMap<String, List<IslandMap.Known>>()

	fun known(terrain: CrossTerrain): List<IslandMap.Known> = known.getOrPut(terrain.key) {
		val (x, y, z, sizeX, sizeY) = terrain.box()
		val width = sizeX / 16
		val chunks = Array(width * (terrain.box()[5] / 16)) {
			val chunkX = (x shr 4) + it % width
			val chunkZ = (z shr 4) + it / width
			if (terrain.hasChunk(chunkX, chunkZ)) ChunkStands.read(terrain.cells, chunkX, chunkZ, y, y + sizeY + 2) else null
		}
		val map = StandMap(terrain.cells, WalkPhysics.VANILLA, x shr 4, z shr 4, width, chunks)
		chunks.indices.mapNotNull { index -> chunks[index]?.let { IslandMap.Known(it, map.laddersFrom(index)) } }
	}
}
