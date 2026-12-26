package de.xclipsen.ircbridge.automation.travel

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * What the plans of the walk know of the chunks ([ChunkStands]) and of the climbs and leaps in them, kept from one plan to the next: a chunk
 * is read once and again when one of its blocks changed. Used on the planner's thread; [blockChanged] comes from the client's.
 */
internal object StandCache {
	private class Entry(chunk: Any, val stands: ChunkStands) {
		val chunk = WeakReference(chunk)
		/** The climbs and leaps of [body], found with these chunks [around]. */
		var moves: StandMap.ChunkMoves? = null
		var body: WalkPhysics? = null
		var around: Array<ChunkStands?> = arrayOfNulls(9)
	}

	@Volatile
	private var entries = Long2ObjectOpenHashMap<Entry>()
	private val changed: MutableSet<Long> = ConcurrentHashMap.newKeySet()

	/** Nobody asked for a map since the last [clear]: changes need not be noted. */
	@Volatile
	private var isIdle = true

	/** Chunks read, for the walks' clock and the tests. */
	var reads = 0
		private set

	/** The chunks of [world] for a body with [physics]. */
	fun map(world: ChunkCells, physics: WalkPhysics): StandMap {
		isIdle = false
		val before = entries
		changed.toList().forEach {
			changed.remove(it)
			before.remove(it)
		}
		val known = Long2ObjectOpenHashMap<Entry>()
		val used = arrayOfNulls<Entry>(world.size)
		val stands = Array(world.size) { index ->
			val chunk = world.chunk(index) ?: return@Array null
			val key = ChunkPos.pack(world.chunkX(index), world.chunkZ(index))
			val entry = before.get(key)?.takeIf { it.chunk.get() === chunk } ?: Entry(chunk, world.stands(index)).also { reads++ }
			known.put(key, entry)
			used[index] = entry
			entry.stands
		}
		entries = known
		return StandMap(world, physics, world.chunkX(0), world.chunkZ(0), world.width, stands) { index, make ->
			val entry = checkNotNull(used[index])
			val around = Array(9) { stands.getOrNull(index + it % 3 - 1 + (it / 3 - 1) * world.width) }
			entry.moves?.takeIf { entry.body?.sameAs(physics) == true && around.indices.all { at -> around[at] === entry.around[at] } } ?: make().also {
				entry.moves = it
				entry.body = physics
				entry.around = around
			}
		}
	}

	/** Client thread: the block at [pos] is another one now. What lies beside it is judged by it too. */
	fun blockChanged(pos: BlockPos) {
		if (isIdle) return
		for (x in (pos.x - BESIDE shr 4)..(pos.x + BESIDE shr 4)) for (z in (pos.z - BESIDE shr 4)..(pos.z + BESIDE shr 4)) changed.add(ChunkPos.pack(x, z))
	}

	/** Another world: nothing here is of use there. */
	fun clear() {
		isIdle = true
		entries = Long2ObjectOpenHashMap()
		changed.clear()
	}

	/** Lava so many blocks beside a place still counts for it. */
	private const val BESIDE = 2
}
