package de.xclipsen.ircbridge.automation.travel.cross

import de.xclipsen.ircbridge.automation.travel.ChunkCells
import de.xclipsen.ircbridge.automation.travel.ChunkStands
import de.xclipsen.ircbridge.automation.travel.NearCells
import de.xclipsen.ircbridge.automation.travel.StandMap
import de.xclipsen.ircbridge.automation.travel.WalkPhysics
import net.minecraft.world.level.ChunkPos
import java.lang.reflect.Method

/**
 * What the walks looked up of the chunks for their long plans ([de.xclipsen.ircbridge.automation.travel.StandCache]), kept from one walk to
 * the next: no block of a stored island ever changes. [CrossClock] counts every look all the same.
 */
internal object CrossLooks {
	/** One chunk with chunks [beside] it that were loaded or not; the last climbs and leaps found in it, by [body] and with those [around]. */
	private class Known(val beside: List<Int>, val stands: ChunkStands) {
		var body: WalkPhysics? = null
		var around: List<ChunkStands?> = emptyList()
		var moves: StandMap.ChunkMoves? = null
	}

	private val movesFrom: Method = StandMap::class.java.getDeclaredMethod("movesFrom", Int::class.java, ChunkStands::class.java).apply { isAccessible = true }
	private val physics = StandMap::class.java.getDeclaredField("physics").apply { isAccessible = true }

	private var terrain: CrossTerrain? = null
	/** By `ChunkPos.pack`, the one used last in front. */
	private val chunks = HashMap<Long, ArrayDeque<Known>>()

	/** For [ChunkCells.stands]. */
	@JvmStatic
	fun stands(world: ChunkCells, index: Int, near: NearCells): ChunkStands {
		val here = (world.chunk(index) as CrossChunk).terrain
		if (here !== terrain) {
			terrain = here
			chunks.clear()
		}
		val x = world.chunkX(index)
		val z = world.chunkZ(index)
		val beside = (0 until 9).map { state(world, index % world.width + it % 3 - 1, index / world.width + it / 3 - 1, x + it % 3 - 1, z + it / 3 - 1) }
		val known = chunks.getOrPut(ChunkPos.pack(x, z)) { ArrayDeque() }
		take(known) { it.beside == beside }?.let { return it.stands }
		while (known.size >= MOST) known.removeLast()
		return Known(beside, world.stands(index, near)).also(known::addFirst).stands
	}

	/** Loaded, or what is there instead. */
	private fun state(world: ChunkCells, column: Int, row: Int, chunkX: Int, chunkZ: Int): Int =
		if (column in 0 until world.width && row * world.width + column in 0 until world.size && world.chunk(row * world.width + column) != null) -1 else world.flags(chunkX shl 4, ANY_HEIGHT, chunkZ shl 4)

	/** For the private one of [StandMap]. */
	@JvmStatic
	fun movesFrom(map: StandMap, index: Int, chunk: ChunkStands): StandMap.ChunkMoves {
		val known = chunks[ChunkPos.pack(chunk.chunkX, chunk.chunkZ)]?.let { all -> take(all) { it.stands === chunk || it.stands.sameAs(chunk) } } ?: return find(map, index, chunk)
		val body = physics.get(map) as WalkPhysics
		val around = (0 until 25).map { map.index(chunk.chunkX + it % 5 - 2, chunk.chunkZ + it / 5 - 2).let { at -> if (at < 0) null else map.chunk(at) } }
		known.moves?.let { if (known.body!!.sameAs(body) && around.indices.all { at -> same(around[at], known.around[at]) }) return it }
		return find(map, index, chunk).also {
			known.body = body
			known.around = around
			known.moves = it
		}
	}

	private fun same(one: ChunkStands?, other: ChunkStands?): Boolean = one === other || one != null && other != null && one.sameAs(other)

	private fun find(map: StandMap, index: Int, chunk: ChunkStands) = movesFrom.invoke(map, index, chunk) as StandMap.ChunkMoves

	private inline fun take(known: ArrayDeque<Known>, which: (Known) -> Boolean): Known? {
		val at = known.indexOfFirst(which)
		return if (at < 0) null else known.removeAt(at).also(known::addFirst)
	}

	private const val ANY_HEIGHT = 100
	/** So many of one chunk: at the edge of what is loaded it looks different. */
	private const val MOST = 3
}
