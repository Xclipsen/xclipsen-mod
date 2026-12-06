package de.xclipsen.ircbridge.automation

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus

/** Chunks the server really sent to the client, for etherwarp rays and the Hideonleaf world snapshot. */
internal object LoadedChunks {
	private const val BOBBY_FAKE_CHUNK = "de.johni0702.minecraft.bobby.FakeChunk"

	/**
	 * The loaded chunk at [chunkX], [chunkZ] or null. Bobby's cached "fake" chunks also answer getChunk (and hasChunk),
	 * but may be stale or even from another Hypixel island sharing the dimension name: they count as unloaded.
	 */
	fun get(level: ClientLevel, chunkX: Int, chunkZ: Int): LevelChunk? =
		level.chunkSource.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false)?.takeUnless { it.javaClass.name == BOBBY_FAKE_CHUNK }
}
